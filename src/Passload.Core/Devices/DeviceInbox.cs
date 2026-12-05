using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Passload.Core;

public sealed record LinkedDevice(string Id, string Name);
public sealed record DeviceInvitation(string Code, DateTimeOffset ExpiresAt);
public sealed record DeviceDelivery(string DeviceName, string? Text, IReadOnlyList<string> Paths, bool Local);

/// <summary>Receives pushes from remembered devices. An invitation lives only in this process.</summary>
public sealed class DeviceInbox : IAsyncDisposable
{
    public const int Port = DeviceWire.Port;
    public const int DeviceLimit = 8;
    public const int DeviceNameLimit = 80;
    private readonly object _gate = new();
    private readonly CancellationTokenSource _stop = new();
    private readonly Dictionary<string, Slot> _devices = new();
    private readonly SemaphoreSlim _connections = new(8);
    private readonly DeviceRelay? _relay;
    private readonly int _port;
    private readonly string _registry;
    private readonly string _desktop;
    private readonly string _name = DeviceWire.Name(Environment.MachineName, "Passload");
    private readonly HashSet<Task> _workers = [];
    private Slot? _invite;
    private int _receiving;
    private bool _lanStarted;
    private bool _stopped;

    private sealed record Registration(string Id, string Name, string Secret);
    private sealed record Hello(string Id, string Kind, string? Name);
    private sealed record Reply(string Kind, string? Name = null, string? Secret = null, string? Challenge = null);
    private sealed record Receipt(bool Ok);

    private sealed class Slot(byte[] root, CancellationTokenSource stop)
    {
        public readonly byte[] Root = root;
        public readonly string Tag = DeviceWire.Hex(DeviceWire.Key(root, "lan"));
        public readonly CancellationTokenSource Stop = stop;
        public readonly SemaphoreSlim Busy = new(1);
        public volatile Registration? Device;
        public DeviceInvitation? Invitation { get; init; }
        public string? PairRequest { get; set; }
        public Reply? PairReply { get; set; }
    }

    public DeviceInbox(string stateDirectory, string? desktop = null) : this(stateDirectory, desktop, DeviceRelay.Public) { }

    internal DeviceInbox(string stateDirectory, string? desktop, Uri? relay, int port = Port)
    {
        _registry = Path.Combine(stateDirectory, "devices.json");
        _desktop = desktop ?? Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
        if (string.IsNullOrEmpty(_desktop))
            _desktop = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Desktop");
        _relay = relay is null ? null : new DeviceRelay(relay);
        _port = port;
        foreach (var registration in LoadRegistry())
        {
            var root = Convert.FromHexString(registration.Secret);
            var slot = new Slot(root, CancellationTokenSource.CreateLinkedTokenSource(_stop.Token)) { Device = registration };
            _devices.TryAdd(registration.Id, slot);
        }
        lock (_gate)
        {
            if (_devices.Count > 0) StartLan();
            foreach (var slot in _devices.Values) StartRelay(slot);
        }
    }

    public event Action? Changed;
    public event Action<DeviceDelivery>? Delivered;

    public bool IsReceiving => Volatile.Read(ref _receiving) != 0;
    public IReadOnlyList<LinkedDevice> Devices
    {
        get { lock (_gate) return _devices.Values.Select(s => new LinkedDevice(s.Device!.Id, s.Device.Name)).ToArray(); }
    }

    public DeviceInvitation? Invitation
    {
        get
        {
            lock (_gate) return _invite is { PairReply: null, Invitation: { } invite } && invite.ExpiresAt > DateTimeOffset.UtcNow
                ? invite : null;
        }
    }

    public DeviceInvitation Invite()
    {
        DeviceInvitation invitation;
        lock (_gate)
        {
            ObjectDisposedException.ThrowIf(_stopped, this);
            if (_devices.Count >= DeviceLimit) throw new InvalidOperationException(Locale.Text("DeviceLimit", DeviceLimit));
            _invite?.Stop.Cancel();
            invitation = new DeviceInvitation(DeviceWire.GenerateCode(), DateTimeOffset.UtcNow.AddMinutes(10));
            var expiry = CancellationTokenSource.CreateLinkedTokenSource(_stop.Token);
            expiry.CancelAfter(invitation.ExpiresAt - DateTimeOffset.UtcNow);
            var slot = new Slot(Encoding.ASCII.GetBytes(invitation.Code), expiry) { Invitation = invitation };
            _invite = slot;
            StartLan();
            StartRelay(slot);
            Track(async () =>
            {
                try { await Task.Delay(Timeout.InfiniteTimeSpan, expiry.Token); }
                catch (OperationCanceledException) { }
                lock (_gate) if (_invite == slot) _invite = null;
                if (!_stop.IsCancellationRequested) Changed?.Invoke();
            });
        }
        Changed?.Invoke();
        return invitation;
    }

    public void Rename(string id, string name)
    {
        lock (_gate)
        {
            if (!_devices.TryGetValue(id, out var slot)) return;
            var current = slot.Device!;
            var renamed = current with { Name = DeviceWire.Name(name, current.Name, DeviceNameLimit) };
            if (renamed == current) return;
            SaveRegistry(_devices.Values.Select(device => device == slot ? renamed : device.Device!));
            slot.Device = renamed;
        }
        Changed?.Invoke();
    }

    public void Forget(string id)
    {
        lock (_gate)
        {
            if (!_devices.TryGetValue(id, out var slot)) return;
            SaveRegistry(_devices.Values.Where(s => s != slot).Select(s => s.Device!));
            _devices.Remove(id);
            slot.Stop.Cancel();
            if (_invite?.PairReply?.Secret == slot.Device!.Secret)
            {
                _invite?.Stop.Cancel();
                _invite = null;
            }
        }
        Changed?.Invoke();
    }

    private Registration[] LoadRegistry()
    {
        try
        {
            if (!File.Exists(_registry)) return [];
            return DeviceWire.FromJson<Registration[]>(File.ReadAllBytes(_registry)).Where(r => r is not null &&
                DeviceWire.IsId(r.Id) && r.Secret is { Length: 64 } && r.Secret.All(Uri.IsHexDigit) && !string.IsNullOrWhiteSpace(r.Name))
                .Take(DeviceLimit).ToArray();
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or JsonException) { return []; }
    }

    private void SaveRegistry(IEnumerable<Registration> registrations)
    {
        var directory = Path.GetDirectoryName(_registry)!;
        if (OperatingSystem.IsWindows()) Directory.CreateDirectory(directory);
        else Directory.CreateDirectory(directory, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
        var temporary = _registry + "." + DeviceWire.Id();
        try
        {
            var options = new FileStreamOptions { Mode = FileMode.CreateNew, Access = FileAccess.Write, Share = FileShare.None };
            if (!OperatingSystem.IsWindows()) options.UnixCreateMode = UnixFileMode.UserRead | UnixFileMode.UserWrite;
            using (var output = new FileStream(temporary, options))
            {
                output.Write(DeviceWire.JsonBytes(registrations.ToArray()));
                output.Flush(flushToDisk: true);
            }
            File.Move(temporary, _registry, overwrite: true);
        }
        finally { File.Delete(temporary); }
    }

    private Slot? Resolve(string tag)
    {
        lock (_gate)
        {
            if (_invite is { } invite && invite.Tag == tag && !invite.Stop.IsCancellationRequested) return invite;
            return _devices.Values.FirstOrDefault(slot => slot.Tag == tag);
        }
    }

    private void StartLan()
    {
        if (_lanStarted || _port == 0) return;
        _lanStarted = true;
        Track(ListenDiscoveryAsync);
        Track(ListenTcpAsync);
    }

    private void Track(Func<Task> run)
    {
        lock (_gate)
        {
            if (_stopped) return;
            var work = Task.Run(run);
            _workers.Add(work);
            _ = work.ContinueWith(task =>
            {
                _ = task.Exception;
                lock (_gate) _workers.Remove(task);
            }, CancellationToken.None, TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default);
        }
    }

    private async Task ListenDiscoveryAsync()
    {
        while (!_stop.IsCancellationRequested)
        {
            try
            {
                using var udp = new UdpClient(new IPEndPoint(IPAddress.Any, _port));
                // A late duplicate reply can reach a phone that has already closed its discovery socket.
                // Windows otherwise reports that ICMP message on the shared listener's next receive.
                if (OperatingSystem.IsWindows())
                    udp.Client.IOControl(unchecked((int)0x9800000C), new byte[4], null); // SIO_UDP_CONNRESET
                while (true)
                {
                    var probe = await udp.ReceiveAsync(_stop.Token);
                    if (probe.Buffer.Length != 48 || !NetworkInfo.IsLocalPeer(probe.RemoteEndPoint.Address)) continue;
                    var slot = Resolve(DeviceWire.Hex(probe.Buffer.AsSpan(0, 32)));
                    if (slot is null) continue;
                    var answer = DeviceWire.Key(slot.Root, "discover/" + DeviceWire.Hex(probe.Buffer.AsSpan(32)));
                    await udp.SendAsync(answer, probe.RemoteEndPoint, _stop.Token);
                }
            }
            catch (SocketException)
            {
                if (!_stop.IsCancellationRequested) await Task.Delay(TimeSpan.FromSeconds(3), _stop.Token);
            }
        }
    }

    private async Task ListenTcpAsync()
    {
        while (!_stop.IsCancellationRequested)
        {
            var incoming = new TcpListener(IPAddress.Any, _port);
            try
            {
                incoming.Start(16);
                while (true)
                {
                    var client = await incoming.AcceptTcpClientAsync(_stop.Token);
                    if (client.Client.RemoteEndPoint is not IPEndPoint endpoint || !NetworkInfo.IsLocalPeer(endpoint.Address) || !_connections.Wait(0))
                    {
                        client.Dispose();
                        continue;
                    }
                    lock (_gate)
                    {
                        if (_stopped) { client.Dispose(); _connections.Release(); break; }
                        Track(async () =>
                        {
                            using (client) try { await HandleTcpAsync(client); }
                            catch (Exception ex) when (ConnectionFault(ex)) { }
                            finally { _connections.Release(); }
                        });
                    }
                }
            }
            catch (SocketException)
            {
                if (!_stop.IsCancellationRequested) await Task.Delay(TimeSpan.FromSeconds(30), _stop.Token);
            }
            finally { incoming.Stop(); }
        }
    }

    private async Task HandleTcpAsync(TcpClient client)
    {
        client.NoDelay = true;
        await using var stream = client.GetStream();
        using var handshake = CancellationTokenSource.CreateLinkedTokenSource(_stop.Token);
        handshake.CancelAfter(TimeSpan.FromSeconds(8));
        var tag = new byte[32];
        await stream.ReadExactlyAsync(tag, handshake.Token);
        if (Resolve(DeviceWire.Hex(tag)) is not { } slot) return;
        var hello = await ReadHelloAsync(slot, stream, handshake.Token);
        await HandleAsync(slot, hello,
            (route, key, data, cancel) => DeviceWire.WriteAsync(stream, key, 0, data, cancel),
            (_, run, cancel) => run(stream, cancel), true, slot.Stop.Token);
    }

    private void StartRelay(Slot slot)
    {
        if (_relay is not null) Track(() => ListenRelayAsync(slot, _relay));
    }

    private async Task ListenRelayAsync(Slot slot, DeviceRelay relay)
    {
        var token = slot.Stop.Token;
        var failures = 0;
        while (!token.IsCancellationRequested)
        {
            var started = Environment.TickCount64;
            try
            {
                var hello = await relay.ReadAsync(slot.Root, "hello", TimeSpan.FromSeconds(70),
                    (stream, cancel) => ReadHelloAsync(slot, stream, cancel), token);
                await HandleAsync(slot, hello,
                    (route, key, data, cancel) => relay.PostAsync(slot.Root, route, key, data, cancel),
                    (route, run, cancel) => relay.ReadAsync(slot.Root, route, TimeSpan.FromHours(12), run, cancel), false, token);
                failures = 0;
            }
            catch (Exception ex) when (ConnectionFault(ex))
            {
                if (token.IsCancellationRequested) break;
                var idle = Environment.TickCount64 - started >= 55_000;
                failures = idle ? 0 : Math.Min(failures + 1, 4);
                await Task.Delay(idle ? 150 : 1000 * (1 << failures), token);
            }
        }
    }

    private static async Task<Hello> ReadHelloAsync(Slot slot, Stream stream, CancellationToken token)
    {
        var hello = DeviceWire.FromJson<Hello>(await DeviceWire.ReadAsync(stream, DeviceWire.Key(slot.Root, "hello"), 0,
            DeviceWire.ControlSize, token));
        if (!DeviceWire.IsId(hello.Id) || hello.Kind != (slot.Device is null ? "pair" : "send")) throw new InvalidDataException();
        return hello;
    }

    private async Task HandleAsync(Slot slot, Hello hello, Func<string, byte[], byte[], CancellationToken, Task> reply,
        Func<string, Func<Stream, CancellationToken, Task<DeviceDelivery>>, CancellationToken, Task<DeviceDelivery>> receive,
        bool local, CancellationToken token)
    {
        if (!await slot.Busy.WaitAsync(0, token)) return;
        try
        {
            var response = slot.Device is null ? Pair(slot, hello, token) : new Reply("ready", Challenge: DeviceWire.Id());
            var replyRoute = "reply/" + hello.Id;
            await reply(replyRoute, DeviceWire.Key(slot.Root, replyRoute), DeviceWire.JsonBytes(response), token);
            if (response.Challenge is null) return;

            var session = hello.Id + "/" + response.Challenge;
            var dataRoute = "data/" + session;
            var receiptRoute = "receipt/" + session;
            // Bound the wait for the sender to start. Individual frames also have an idle deadline.
            using var transfer = CancellationTokenSource.CreateLinkedTokenSource(token);
            transfer.CancelAfter(TimeSpan.FromSeconds(35));
            Interlocked.Increment(ref _receiving);
            try
            {
                DeviceDelivery? delivery = null;
                try
                {
                    delivery = await receive(dataRoute, (stream, cancel) =>
                    {
                        transfer.CancelAfter(Timeout.InfiniteTimeSpan);
                        return DeviceFiles.ReceiveAsync(_desktop, slot.Device!.Name, local, stream, DeviceWire.Key(slot.Root, dataRoute), cancel);
                    }, transfer.Token);
                }
                catch (Exception ex) when (ConnectionFault(ex) && !token.IsCancellationRequested) { }
                if (delivery is not null) Delivered?.Invoke(delivery);
                await reply(receiptRoute, DeviceWire.Key(slot.Root, receiptRoute), DeviceWire.JsonBytes(new Receipt(delivery is not null)), token);
            }
            finally { Interlocked.Decrement(ref _receiving); }
        }
        finally { slot.Busy.Release(); }
    }

    private Reply Pair(Slot invitation, Hello hello, CancellationToken token)
    {
        Reply result;
        lock (_gate)
        {
            token.ThrowIfCancellationRequested();
            if (invitation.PairReply is { } used) return invitation.PairRequest == hello.Id ? used : new Reply("expired");
            if (_invite != invitation || _devices.Count >= DeviceLimit) return new Reply("expired");

            var root = RandomNumberGenerator.GetBytes(32);
            var registration = new Registration(DeviceWire.Id(), DeviceWire.Name(hello.Name, "Android"), DeviceWire.Hex(root));
            SaveRegistry(_devices.Values.Select(s => s.Device!).Append(registration));
            var device = new Slot(root, CancellationTokenSource.CreateLinkedTokenSource(_stop.Token)) { Device = registration };
            _devices.Add(registration.Id, device);
            invitation.PairRequest = hello.Id;
            result = invitation.PairReply = new Reply("paired", _name, registration.Secret);
            StartRelay(device);
        }
        Changed?.Invoke();
        return result;
    }

    private static bool ConnectionFault(Exception ex) => ex is IOException or InvalidDataException or HttpRequestException or SocketException
        or CryptographicException or JsonException or OperationCanceledException or UnauthorizedAccessException;

    public async ValueTask DisposeAsync()
    {
        Task[] workers;
        lock (_gate)
        {
            if (_stopped) return;
            _stopped = true;
            workers = _workers.ToArray();
        }
        _stop.Cancel();
        try { await Task.WhenAll(workers); }
        catch (OperationCanceledException) { }
        finally
        {
            _connections.Dispose();
            _relay?.Dispose();
            _stop.Dispose();
        }
    }
}
