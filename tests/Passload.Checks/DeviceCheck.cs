using System.Globalization;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Passload.Core;

namespace Passload.Checks;

internal static class DeviceCheck
{
    public static async Task RunAsync()
    {
        using var limit = new CancellationTokenSource(TimeSpan.FromSeconds(25));
        var token = limit.Token;
        var workspace = Directory.CreateTempSubdirectory("passload-devices-");
        var desktop = workspace.CreateSubdirectory("desktop").FullName;
        var state = Path.Combine(workspace.FullName, "state");
        var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var port = ((IPEndPoint)listener.LocalEndpoint).Port;
        listener.Stop();
        try
        {
            const string renamed = "Téléphone du salon.2";
            var started = DateTime.Now;
            byte[] secret;
            string phone;
            await using (var inbox = new DeviceInbox(state, desktop, null, port))
            {
                var invite = inbox.Invite();
                Require(invite.Code.Length == 16 && DeviceQr.Png(invite.Code).Length > 50, "code + QR");
                var code = Encoding.ASCII.GetBytes(invite.Code);
                Require(await FindAsync(port, code, token), "UDP discovery authenticates the computer");
                var first = DeviceWire.Id();
                var pair = await PairAsync(port, code, first, token);
                secret = Convert.FromHexString(pair.GetProperty("secret").GetString()!);
                var same = await PairAsync(port, code, first, token);
                Require(pair.GetProperty("secret").GetString() == same.GetProperty("secret").GetString(), "pairing can repeat after a dropped reply");
                var replay = await PairAsync(port, code, DeviceWire.Id(), token);
                Require(replay.GetProperty("kind").GetString() == "expired", "different phone cannot reuse the invitation");
                phone = inbox.Devices.Single().Id;
                inbox.Rename(phone, "  " + renamed + "  ");
                inbox.Rename(phone, "  ");
                Require(inbox.Devices.Single() == new LinkedDevice(phone, renamed), "rename keeps the association and ignores a blank name");
                Require(inbox.Invitation is null && !File.ReadAllText(Path.Combine(state, "devices.json")).Contains(invite.Code), "only the durable secret is stored");
            }

            await using var reloaded = new DeviceInbox(state, desktop, null, port);
            Require(reloaded.Devices.Single() == new LinkedDevice(phone, renamed) && await FindAsync(port, secret, token),
                "the renamed device and original key survive a restart");
            var eventReceived = new TaskCompletionSource<DeviceDelivery>(TaskCreationOptions.RunContinuationsAsynchronously);
            reloaded.Delivered += delivery => eventReceived.TrySetResult(delivery);
            var value = RandomNumberGenerator.GetBytes(DeviceWire.FrameSize);
            using (var client = await JoinAsync(port, secret, "send", DeviceWire.Id(), token))
            {
                await DeviceWire.WriteAsync(client.Stream, client.DataKey, 0, DeviceWire.JsonBytes(new
                {
                    text = "https://example.com/café?a=1",
                    files = new[] { "../CON.txt", "nul.lnk", "CON.txt" }
                }), token);
                await DeviceWire.WriteAsync(client.Stream, client.DataKey, 1, value, token);
                foreach (var index in new[] { 2, 3, 4 }) await DeviceWire.WriteAsync(client.Stream, client.DataKey, index, [], token);
                var receipt = await DeviceWire.ReadAsync(client.Stream, client.ReceiptKey, 0, DeviceWire.ControlSize, token);
                Require(DeviceWire.FromJson<JsonElement>(receipt).GetProperty("ok").GetBoolean(), "delivery acknowledged after publishing");
                await WaitForCloseAsync(client.Stream, token);
            }
            var receiptDelivery = await eventReceived.Task.WaitAsync(token);
            var delivered = receiptDelivery.Paths.Single();
            var dates = new[] { started, DateTime.Now }.Select(time => time.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture));
            Require(receiptDelivery.Local && receiptDelivery.DeviceName == renamed && Path.GetDirectoryName(delivered) == desktop &&
                dates.Any(date => Path.GetFileName(delivered) == $"Passload - {renamed} - {date}") &&
                File.ReadAllBytes(Path.Combine(delivered, "_CON.txt")).SequenceEqual(value) &&
                File.Exists(Path.Combine(delivered, "_nul.lnk.download")) && File.Exists(Path.Combine(delivered, "_CON (2).txt")) &&
                File.ReadAllText(Path.Combine(delivered, "Passload.txt")) == receiptDelivery.Text, "safe local multi-file and URL delivery");

            using (var single = await JoinAsync(port, secret, "send", DeviceWire.Id(), token))
            {
                await DeviceWire.WriteAsync(single.Stream, single.DataKey, 0, DeviceWire.JsonBytes(new { files = new[] { "preuve.txt" } }), token);
                await DeviceWire.WriteAsync(single.Stream, single.DataKey, 1, Encoding.UTF8.GetBytes("réception simple"), token);
                await DeviceWire.WriteAsync(single.Stream, single.DataKey, 2, [], token);
                var receipt = await DeviceWire.ReadAsync(single.Stream, single.ReceiptKey, 0, DeviceWire.ControlSize, token);
                Require(DeviceWire.FromJson<JsonElement>(receipt).GetProperty("ok").GetBoolean(), "single file delivered");
                await WaitForCloseAsync(single.Stream, token);
            }
            var singlePath = Directory.EnumerateFiles(desktop).Single();
            Require(dates.Append(DateTime.Now.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture)).Any(date =>
                Path.GetFileName(singlePath) == $"preuve - {date}.txt") && File.ReadAllText(singlePath) == "réception simple",
                "single file has the reception date and keeps its extension");

            using (var interrupted = await JoinAsync(port, secret, "send", DeviceWire.Id(), token))
            {
                await DeviceWire.WriteAsync(interrupted.Stream, interrupted.DataKey, 0,
                    DeviceWire.JsonBytes(new { files = new[] { "partial.bin" } }), token);
                interrupted.Socket.Client.Shutdown(SocketShutdown.Send);
                var receipt = await DeviceWire.ReadAsync(interrupted.Stream, interrupted.ReceiptKey, 0, DeviceWire.ControlSize, token);
                Require(!DeviceWire.FromJson<JsonElement>(receipt).GetProperty("ok").GetBoolean(), "interrupted transfer is not acknowledged");
                await WaitForCloseAsync(interrupted.Stream, token);
            }
            Require(Directory.GetFileSystemEntries(desktop).ToHashSet().SetEquals([delivered, singlePath]), "interrupted data removed from desktop");
            reloaded.Forget(phone);
            Require(reloaded.Devices.Count == 0 && !await FindAsync(port, secret, token, tries: 1), "forgetting revokes the durable key");
        }
        finally { workspace.Delete(recursive: true); }
    }

    public static async Task FixtureAsync(string folder, string mode)
    {
        using var limit = new CancellationTokenSource(TimeSpan.FromMinutes(3));
        Directory.CreateDirectory(folder);
        var state = Path.Combine(folder, "state");
        var desktop = Path.Combine(folder, "desktop");
        var local = mode == "lan";
        await using var inbox = new DeviceInbox(state, desktop, local ? null : DeviceRelay.Public, local ? DeviceInbox.Port : 0);
        var invite = inbox.Invite();
        inbox.Delivered += delivery => File.WriteAllText(Path.Combine(folder, "delivered"), delivery.Local ? "lan" : "relay");
        await File.WriteAllBytesAsync(Path.Combine(folder, "qr.png"), DeviceQr.Png(invite.Code), limit.Token);
        await File.WriteAllTextAsync(Path.Combine(folder, "code"), invite.Code, limit.Token);
        while (!File.Exists(Path.Combine(folder, "done"))) await Task.Delay(150, limit.Token);
    }

    private static async Task<bool> FindAsync(int port, byte[] key, CancellationToken token, int tries = 10)
    {
        using var udp = new UdpClient();
        var nonce = RandomNumberGenerator.GetBytes(16);
        var probe = DeviceWire.Key(key, "lan").Concat(nonce).ToArray();
        var expected = DeviceWire.Key(key, "discover/" + DeviceWire.Hex(nonce));
        for (var i = 0; i < tries; i++)
        {
            await udp.SendAsync(probe, new IPEndPoint(IPAddress.Loopback, port), token);
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
            timeout.CancelAfter(220);
            try { return (await udp.ReceiveAsync(timeout.Token)).Buffer.SequenceEqual(expected); }
            catch (OperationCanceledException) when (!token.IsCancellationRequested) { }
            catch (SocketException ex) when (ex.SocketErrorCode is SocketError.ConnectionReset or SocketError.ConnectionRefused)
            {
                // The old listener can have closed before the replacement has bound its port.
                await Task.Delay(150, token);
            }
        }
        return false;
    }

    private static async Task<JsonElement> PairAsync(int port, byte[] key, string id, CancellationToken token)
    {
        using var pair = await JoinAsync(port, key, "pair", id, token);
        await WaitForCloseAsync(pair.Stream, token);
        return pair.Reply;
    }

    private static async Task WaitForCloseAsync(NetworkStream stream, CancellationToken token)
    {
        // The reply can arrive before the receiver has released its session slot.
        if (await stream.ReadAsync(new byte[1], token) != 0) throw new InvalidDataException("Unexpected bytes after the final reply");
    }

    private sealed record Client(TcpClient Socket, NetworkStream Stream, JsonElement Reply, byte[] DataKey, byte[] ReceiptKey) : IDisposable
    {
        public void Dispose() => Socket.Dispose();
    }

    private static async Task<Client> JoinAsync(int port, byte[] key, string operation, string id, CancellationToken token)
    {
        var client = new TcpClient();
        try
        {
            await client.ConnectAsync(IPAddress.Loopback, port, token);
            var stream = client.GetStream();
            await stream.WriteAsync(DeviceWire.Key(key, "lan"), token);
            await DeviceWire.WriteAsync(stream, DeviceWire.Key(key, "hello"), 0,
                DeviceWire.JsonBytes(new { id, kind = operation, name = "Test phone" }), token);
            var response = await DeviceWire.ReadAsync(stream, DeviceWire.Key(key, "reply/" + id), 0, DeviceWire.ControlSize, token);
            var answer = DeviceWire.FromJson<JsonElement>(response);
            var suffix = answer.TryGetProperty("challenge", out var challenge) ? id + "/" + challenge.GetString() : "";
            return new Client(client, stream, answer, DeviceWire.Key(key, "data/" + suffix), DeviceWire.Key(key, "receipt/" + suffix));
        }
        catch { client.Dispose(); throw; }
    }

    private static void Require(bool passed, string label)
    {
        if (!passed) throw new InvalidOperationException(label);
        Console.WriteLine("OK   " + label);
    }
}
