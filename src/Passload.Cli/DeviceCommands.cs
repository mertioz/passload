using System.Diagnostics;
using System.IO.Pipes;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Xml.Linq;
using Passload.Core;

namespace Passload.Cli;

internal static class DeviceCommands
{
    private const string Label = "site.aymen.Passload.Devices";
    private const string RenameCommand = "--rename-device ";
    private static readonly string Home = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
    private static readonly string Config = Environment.GetEnvironmentVariable("XDG_CONFIG_HOME") is { Length: > 0 } directory && Path.IsPathFullyQualified(directory)
        ? directory : Path.Combine(Home, ".config");
    private static readonly string State = OperatingSystem.IsMacOS() ? Path.Combine(Home, "Library", "Application Support", "Passload", "device-inbox") :
        Path.Combine(Config, "passload", "device-inbox");
    private static readonly string PipeName = "passload-" + Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(Home)).AsSpan(0, 7));
    private sealed record Response(DeviceInvitation? Invite = null, IReadOnlyList<LinkedDevice>? Devices = null, string? Error = null);

    public static async Task ListenAsync(CancellationToken token)
    {
        using var owner = new Mutex(false, PipeName + "-inbox", out var created);
        if (!created) return;
        await using var inbox = new DeviceInbox(State);
        inbox.Delivered += Notify;
        while (!token.IsCancellationRequested)
        {
            using var pipe = new NamedPipeServerStream(PipeName, PipeDirection.InOut, 1, PipeTransmissionMode.Byte,
                PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
            await pipe.WaitForConnectionAsync(token);
            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
            deadline.CancelAfter(TimeSpan.FromSeconds(4));
            try
            {
                using var input = new StreamReader(pipe, leaveOpen: true);
                using var output = new StreamWriter(pipe, leaveOpen: true);
                var command = await input.ReadLineAsync(deadline.Token);
                Response response;
                try
                {
                    response = command switch
                    {
                        "--pair" => new Response(Invite: inbox.Invite()),
                        "--devices" => new Response(Devices: inbox.Devices),
                        { } value when value.StartsWith("--forget-device ", StringComparison.Ordinal) => Forget(inbox, value[16..]),
                        { } value when value.StartsWith(RenameCommand, StringComparison.Ordinal) => Rename(inbox, value[RenameCommand.Length..]),
                        _ => new Response(Error: Locale.Text("Unavailable"))
                    };
                }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or InvalidOperationException or JsonException)
                { response = new Response(Error: ex.Message); }
                await output.WriteLineAsync(JsonSerializer.Serialize(response).AsMemory(), deadline.Token);
                await output.FlushAsync(deadline.Token);
            }
            catch (Exception ex) when (ex is IOException or OperationCanceledException && !token.IsCancellationRequested) { }
        }
    }

    public static async Task RunAsync(string[] args, CancellationToken token)
    {
        var command = args is ["--rename-device", var id, var name]
            ? RenameCommand + JsonSerializer.Serialize(new[] { id, name })
            : string.Join(' ', args);
        var response = await AskAsync(command, 500, token);
        if (response is null && args[0] == "--pair")
        {
            await StartAsync(token);
            response = await AskAsync(command, 7500, token);
        }
        if (response is null) throw new IOException(Locale.Text("CliDeviceInboxOffline"));
        if (response.Error is { } error) throw new IOException(error);
        if (response.Invite is { } invitation)
        {
            Console.WriteLine(Locale.Text("DesktopPairHint"));
            Console.WriteLine(DeviceQr.Terminal(invitation.Code));
            Console.WriteLine($"{Locale.Text("PairCode")}  {invitation.Code}");
            Console.WriteLine(Locale.Text("PairExpires", invitation.ExpiresAt.LocalDateTime.ToString("t", Locale.Current.Culture)));
        }
        if (response.Devices is { } devices)
        {
            if (devices.Count == 0) Console.WriteLine(Locale.Text("CliNoDevices"));
            foreach (var device in devices) Console.WriteLine($"{device.Id}  {device.Name}");
        }
    }

    private static Response Forget(DeviceInbox inbox, string id)
    {
        inbox.Forget(id);
        return new Response(Devices: inbox.Devices);
    }

    private static Response Rename(DeviceInbox inbox, string payload)
    {
        if (JsonSerializer.Deserialize<string[]>(payload) is not [var id, var name] ||
            !inbox.Devices.Any(device => device.Id == id) || string.IsNullOrWhiteSpace(name))
            return new Response(Error: Locale.Text("Unavailable"));
        inbox.Rename(id, name);
        return new Response(Devices: inbox.Devices);
    }

    private static async Task<Response?> AskAsync(string command, int milliseconds, CancellationToken token)
    {
        using var pipe = new NamedPipeClientStream(".", PipeName, PipeDirection.InOut, PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
        try { await pipe.ConnectAsync(milliseconds, token); }
        catch (TimeoutException) { return null; }
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(TimeSpan.FromSeconds(6));
        using var output = new StreamWriter(pipe, leaveOpen: true);
        using var input = new StreamReader(pipe, leaveOpen: true);
        await output.WriteLineAsync(command.AsMemory(), deadline.Token);
        await output.FlushAsync(deadline.Token);
        var response = await input.ReadLineAsync(deadline.Token) ?? throw new IOException(Locale.Text("CliDeviceInboxOffline"));
        return JsonSerializer.Deserialize<Response>(response);
    }

    private static async Task StartAsync(CancellationToken token)
    {
        var executable = GitHubUpdates.BundlePath ?? throw new InvalidOperationException(Locale.Text("CliDeviceInboxOffline"));
        if (OperatingSystem.IsLinux())
        {
            var folder = Directory.CreateDirectory(Path.Combine(Config, "autostart"));
            var quoted = executable.Replace("\\", "\\\\\\\\").Replace("%", "%%").Replace("\"", "\\\\\"").Replace("$", "\\\\$").Replace("`", "\\\\`");
            if (quoted.IndexOfAny(['\n', '\r']) != -1) throw new IOException(Locale.Text("CliDeviceInboxOffline"));
            File.WriteAllText(Path.Combine(folder.FullName, Label + ".desktop"), $"[Desktop Entry]\nType=Application\nName=Passload\nExec=\"{quoted}\" --listen-devices\nTerminal=false\n");
            Spawn("setsid", ["-f", executable, "--listen-devices"]);
            return;
        }
        if (!OperatingSystem.IsMacOS()) throw new PlatformNotSupportedException(Locale.Text("CliDeviceInboxOffline"));

        var agents = Directory.CreateDirectory(Path.Combine(Home, "Library", "LaunchAgents"));
        var plist = Path.Combine(agents.FullName, Label + ".plist");
        var document = new XDocument(new XDeclaration("1.0", "UTF-8", null),
            new XDocumentType("plist", "-//Apple//DTD PLIST 1.0//EN", "http://www.apple.com/DTDs/PropertyList-1.0.dtd", null),
            new XElement("plist", new XAttribute("version", "1.0"), new XElement("dict",
                new XElement("key", "Label"), new XElement("string", Label),
                new XElement("key", "ProgramArguments"), new XElement("array", new XElement("string", executable), new XElement("string", "--listen-devices")),
                new XElement("key", "RunAtLoad"), new XElement("true"))));
        document.Save(plist);
        using var who = Process.Start(new ProcessStartInfo("/usr/bin/id", "-u") { RedirectStandardOutput = true, UseShellExecute = false })!;
        var uid = (await who.StandardOutput.ReadToEndAsync(token)).Trim();
        var domain = "gui/" + uid;
        if (await RunToolAsync("/bin/launchctl", ["bootstrap", domain, plist], token) != 0)
            await RunToolAsync("/bin/launchctl", ["kickstart", domain + "/" + Label], token);
    }

    private static void Notify(DeviceDelivery delivery)
    {
        var title = Locale.Text("DeviceReceived", delivery.DeviceName);
        var filename = Path.GetFileName(delivery.Paths[0]);
        try
        {
            if (OperatingSystem.IsMacOS()) Spawn("/usr/bin/osascript", ["-e", "on run argv\n display notification (item 2 of argv) with title (item 1 of argv)\nend run", title, filename]);
            else if (OperatingSystem.IsLinux()) Spawn("notify-send", ["--app-name=Passload", "--", title, filename]);
        }
        catch (System.ComponentModel.Win32Exception) { }
    }

    private static ProcessStartInfo Tool(string name, string[] arguments)
    {
        var info = new ProcessStartInfo(name) { UseShellExecute = false };
        foreach (var argument in arguments) info.ArgumentList.Add(argument);
        return info;
    }

    private static void Spawn(string tool, string[] arguments)
    {
        using var process = Process.Start(Tool(tool, arguments));
    }

    private static async Task<int> RunToolAsync(string name, string[] arguments, CancellationToken token)
    {
        var info = Tool(name, arguments);
        info.RedirectStandardError = true;
        using var process = Process.Start(info)!;
        _ = await process.StandardError.ReadToEndAsync(token);
        await process.WaitForExitAsync(token);
        return process.ExitCode;
    }
}
