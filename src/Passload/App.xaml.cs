using System.ComponentModel;
using System.Diagnostics;
using System.Globalization;
using System.Security.Principal;
using System.Security.Cryptography;
using System.Text;
using System.Windows;
using Passload.Core;

namespace Passload;

public partial class App : Application
{
    private Mutex? _instance;
    private EventWaitHandle? _showWindow;
    private RegisteredWaitHandle? _activation;
    private bool _owner;
    private ResourceDictionary? _palette;
    private bool? _nightTheme;

    internal void ApplyTheme(bool night)
    {
        if (_nightTheme == night) return;
        var resources = Resources.MergedDictionaries;
        _palette ??= resources[0];
        var theme = night ? "Night" : "Day";
        var next = new ResourceDictionary
        {
            Source = new Uri($"pack://application:,,,/Passload;component/Themes/{theme}.xaml", UriKind.Absolute)
        };
        resources[resources.IndexOf(_palette)] = next;
        _palette = next;
        _nightTheme = night;
#pragma warning disable WPF0001 // Use the built-in Fluent palette for standard controls and window frames.
        ThemeMode = night ? ThemeMode.Dark : ThemeMode.Light;
#pragma warning restore WPF0001
    }

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        if (e.Args is ["--install-update", var previous, var hash, var presentation] && int.TryParse(previous, out var previousId))
        {
            Shutdown(AppUpdate.Install(previousId, hash, presentation));
            return;
        }
        if (e.Args is ["--authorize-port", var value] && int.TryParse(value, out var port) && port is >= 1024 and <= 65535)
        {
            Shutdown(Firewall.Authorize(port));
            return;
        }
        if (e.Args is ["--authorize-devices"])
        {
            Shutdown(Firewall.AuthorizeDevices());
            return;
        }
        var background = e.Args is ["--background" or "--updated-background" or "--update-incomplete-background"] || DeviceStartup.IsStartupActivation();
        using var identity = WindowsIdentity.GetCurrent();
        var scope = @"Local\Passload-Tls-" + (identity.User?.Value ?? Environment.UserName);
        _showWindow = new EventWaitHandle(false, EventResetMode.AutoReset, scope + "-show");
        _instance = new Mutex(false, scope + "-instance");
        try { _owner = _instance.WaitOne(0); }
        catch (AbandonedMutexException) { _owner = true; }
        if (!_owner)
        {
            if (!background) _showWindow.Set();
            Shutdown();
            return;
        }

        var window = new MainWindow();
        MainWindow = window;
        _activation = ThreadPool.RegisterWaitForSingleObject(_showWindow,
            (_, _) => Dispatcher.BeginInvoke(new Action(window.Reopen)), null, Timeout.Infinite, false);
        window.StartUpdateChecks(e.Args.Length == 1 ? e.Args[0] : null);
        if (background) window.StartInTray();
        else window.Show();
    }

    protected override void OnSessionEnding(SessionEndingCancelEventArgs e)
    {
        base.OnSessionEnding(e);
        if (!e.Cancel && MainWindow is MainWindow window) window.PrepareForSystemExit();
    }

    protected override void OnExit(ExitEventArgs e)
    {
        _activation?.Unregister(null);
        _showWindow?.Dispose();
        if (_owner) _instance?.ReleaseMutex();
        _instance?.Dispose();
        base.OnExit(e);
    }
}

internal static class Firewall
{
    private const int Tcp = 6;
    private const int Udp = 17;
    private const int Inbound = 1;
    private const int Allow = 1;
    private static readonly int[] Profiles = [1, 2, 4];

    public static int AuthorizeDevices() => Authorize(DeviceInbox.Port, Tcp, true) | Authorize(DeviceInbox.Port, Udp, true);

    public static int Authorize(int port) => Authorize(port, Tcp, false);

    private static int Authorize(int port, int protocol, bool local)
    {
        try
        {
            dynamic policy = Activator.CreateInstance(Type.GetTypeFromProgID("HNetCfg.FwPolicy2", true)!)!;
            dynamic rule = Activator.CreateInstance(Type.GetTypeFromProgID("HNetCfg.FWRule", true)!)!;
            var executable = Environment.ProcessPath!;
            var installation = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(executable.ToUpperInvariant())).AsSpan(0, 5));
            var transport = protocol == Tcp ? "TCP" : "UDP";
            rule.Name = $"Passload {transport} {port} ({installation})" + (local ? " LAN" : "");
            rule.Description = Locale.Text("FirewallDescription");
            rule.ApplicationName = executable;
            rule.Protocol = protocol;
            rule.LocalPorts = port.ToString(CultureInfo.InvariantCulture);
            rule.Direction = Inbound;
            rule.Action = Allow;
            rule.Profiles = int.MaxValue;
            if (local) rule.RemoteAddresses = "LocalSubnet";
            rule.Enabled = true;
            policy.Rules.Add(rule);
            return 0;
        }
        catch { return 1; }
    }

    public static async Task EnsureInboundAsync(int port, CancellationToken cancellation)
    {
        cancellation.ThrowIfCancellationRequested();
        if (WindowsPackage.HasIdentity) return;
        if (!NeedsAuthorization(port, Tcp, false)) return;
        try { await RequestAsync(port, cancellation); }
        catch (Win32Exception ex) when (ex.NativeErrorCode == 1223)
        {
            throw new InvalidOperationException(Locale.Text("FirewallNeedsApproval"), ex);
        }
    }

    public static Task EnsureLocalDevicesAsync(CancellationToken cancellation)
    {
        if (WindowsPackage.HasIdentity || !NeedsAuthorization(DeviceInbox.Port, Tcp, true) && !NeedsAuthorization(DeviceInbox.Port, Udp, true))
            return Task.CompletedTask;
        return RequestCommandAsync(["--authorize-devices"], cancellation);
    }

    private static bool NeedsAuthorization(int port, int protocol, bool local)
    {
        try
        {
            dynamic policy = Activator.CreateInstance(Type.GetTypeFromProgID("HNetCfg.FwPolicy2", true)!)!;
            int activeProfiles = policy.CurrentProfileTypes;
            int blockedByDefault = 0;
            foreach (var profile in Profiles)
                if ((activeProfiles & profile) != 0 && policy.FirewallEnabled[profile] && policy.DefaultInboundAction[profile] != Allow)
                    blockedByDefault |= profile;
            if (blockedByDefault == 0) return false;
            foreach (dynamic rule in policy.Rules)
            {
                if (!rule.Enabled || rule.Direction != Inbound || rule.Action != Allow || rule.Protocol != protocol && rule.Protocol != 256 ||
                    rule.RemoteAddresses != "*" && (!local || rule.RemoteAddresses != "LocalSubnet") || rule.LocalAddresses != "*" ||
                    rule.ServiceName is string service && service.Length != 0) continue;
                if (rule.ApplicationName is string app && app.Length != 0 &&
                    !string.Equals(Environment.ExpandEnvironmentVariables(app), Environment.ProcessPath, StringComparison.OrdinalIgnoreCase)) continue;
                if (rule.Protocol == protocol && (rule.RemotePorts != "*" || !IncludesPort((string?)rule.LocalPorts, port))) continue;
                blockedByDefault &= ~(int)rule.Profiles;
                if (blockedByDefault == 0) return false;
            }
            return true;
        }
        catch { return false; } // Windows can still display its own prompt or apply an administrator's rule.
    }

    private static bool IncludesPort(string? ports, int port)
    {
        if (ports == "*") return true;
        return ports?.Split(',').Any(range =>
        {
            var ends = range.Split('-', 2);
            if (!int.TryParse(ends[0], NumberStyles.None, CultureInfo.InvariantCulture, out var first)) return false;
            return ends.Length == 1 ? port == first :
                int.TryParse(ends[1], NumberStyles.None, CultureInfo.InvariantCulture, out var last) && first <= port && port <= last;
        }) == true;
    }

    public static Task RequestAsync(int port, CancellationToken cancellation = default) =>
        RequestCommandAsync(["--authorize-port", port.ToString(CultureInfo.InvariantCulture)], cancellation);

    private static async Task RequestCommandAsync(string[] arguments, CancellationToken cancellation)
    {
        var info = new ProcessStartInfo(Environment.ProcessPath!) { UseShellExecute = true, Verb = "runas", WindowStyle = ProcessWindowStyle.Hidden };
        foreach (var argument in arguments) info.ArgumentList.Add(argument);
        using var process = Process.Start(info) ?? throw new InvalidOperationException(Locale.Text("FirewallOpenFailed"));
        await process.WaitForExitAsync(cancellation);
        if (process.ExitCode != 0) throw new InvalidOperationException(Locale.Text("FirewallSaveFailed"));
    }
}
