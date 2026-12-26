using System.Text;

namespace Passload.Linux;

public partial class MainWindow
{
    private Process? _inhibitor;
    private DateTimeOffset _nextUpdateCheck = DateTimeOffset.UtcNow.AddHours(1);
    private bool _checking;

    private TrayIcon CreateTray()
    {
        var icon = new TrayIcon { Icon = Icon, ToolTipText = "Passload", IsVisible = false };
        icon.Clicked += (_, _) => Reopen();
        icon.Menu = TrayMenu();
        return icon;
    }

    private NativeMenu TrayMenu()
    {
        var open = new NativeMenuItem(Locale.Text("OpenPassload"));
        open.Click += (_, _) => Reopen();
        var quit = new NativeMenuItem(Locale.Text("QuitPassload"));
        quit.Click += (_, _) => ExitFromTray();
        return new NativeMenu { Items = { open, new NativeMenuItemSeparator(), quit } };
    }

    private void UpdateTrayMenu() => _tray.Menu = TrayMenu();

    private void UpdateTray(int count, bool paired)
    {
        _tray.IsVisible = count > 0 || !IsVisible || paired || HasTransferWork;
        _tray.ToolTipText = count > 0 ? Locale.Text(count == 1 ? "TrayLinksOne" : "TrayLinksMany", count) :
            Locale.Text(HasTransferWork ? "TrayBusy" : "TrayBackground");
        if (!HasTransferWork) ReleaseInhibitor();
        else if (_inhibitor == null && File.Exists("/usr/bin/systemd-inhibit"))
        {
            try
            {
                _inhibitor = Process.Start(new ProcessStartInfo("/usr/bin/systemd-inhibit")
                {
                    ArgumentList = { "--what=idle", "--who=Passload", "--why=Passload", "/usr/bin/cat" },
                    RedirectStandardInput = true
                });
            }
            catch (System.ComponentModel.Win32Exception) { }
        }
    }

    private void ReleaseInhibitor()
    {
        _inhibitor?.StandardInput.Close();
        _inhibitor?.Dispose();
        _inhibitor = null;
    }

    private void ApplyDeviceStartup()
    {
        try
        {
            var path = Path.Combine(Path.GetDirectoryName(App.Folder)!, "autostart", "site.aymen.Passload.Desktop.desktop");
            if (!_settings.DeviceStartup || _devices.Devices.Count == 0) { File.Delete(path); return; }
            var executable = GitHubUpdates.BundlePath;
            if (executable == null || executable.IndexOfAny(['\n','\r']) >= 0) return;
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            var quoted = executable.Replace("\\", "\\\\\\\\").Replace("%", "%%").Replace("\"", "\\\\\"").Replace("$", "\\\\$").Replace("`", "\\\\`");
            File.WriteAllText(path, $"[Desktop Entry]\nType=Application\nName=Passload\nExec=\"{quoted}\" --tray\nTerminal=false\n");
        }
        catch (DirectoryNotFoundException) { }
        catch (Exception ex) { Notice(Friendly(ex), true); }
    }

    private void RequestFirewall(object? sender, RoutedEventArgs e)
    {
        try
        {
            foreach (var tool in new[] { "firewall-config", "gufw", "kcmshell6" })
            {
                var file = "/usr/bin/" + tool;
                if (!File.Exists(file)) continue;
                Process.Start(file, tool == "kcmshell6" ? "kcm_firewall" : "");
                Notice($"Passload · TCP {_settings.Port} · TCP/UDP {DeviceInbox.Port}");
                return;
            }
            Notice($"Passload · TCP {_settings.Port} · TCP/UDP {DeviceInbox.Port}", true);
        }
        catch (Exception ex) { Notice(Friendly(ex), true); }
    }

    private async void ShowLicenses(object? sender, RoutedEventArgs e)
    {
        var text = new StringBuilder(ProjectLicense.Read());
        var assembly = typeof(App).Assembly;
        foreach (var name in assembly.GetManifestResourceNames().Where(n => n.EndsWith(".txt") && !n.Contains("WebView2")))
        {
            using var reader = new StreamReader(assembly.GetManifestResourceStream(name)!);
            text.AppendLine().AppendLine(name).AppendLine(reader.ReadToEnd());
        }
        var viewer = new TextBox { IsReadOnly = true, TextWrapping = TextWrapping.Wrap, Height = 410, Text = text.ToString() };
        ScrollViewer.SetVerticalScrollBarVisibility(viewer, ScrollBarVisibility.Auto);
        await Dialog("Licenses", viewer, 650).ShowDialog(this);
    }

    private async void CheckUpdate(object? sender, RoutedEventArgs e) => await CheckUpdatesAsync(true);

    private async Task CheckUpdatesAsync(bool manual)
    {
        if (_checking || _closing || GitHubUpdates.BundlePath is not { } executable) return;
        _checking = true;
        _nextUpdateCheck = DateTimeOffset.UtcNow.AddHours(1);
        CheckUpdateButton.IsEnabled = false;
        if (manual) Notice(Locale.Text("CheckingUpdates"));
        try
        {
            var folder = Path.GetDirectoryName(executable)!;
            var installed = File.Exists(Path.Combine(folder, "package-format"));
            var rid = System.Runtime.InteropServices.RuntimeInformation.ProcessArchitecture == System.Runtime.InteropServices.Architecture.Arm64 ? "arm64" : "x64";
            var asset = await GitHubUpdates.CheckAsync($"passload-linux-{rid}.tar.gz", _lifetime.Token);
            if (asset == null)
            {
                if (manual) Notice(Locale.Text("UpToDate", GitHubUpdates.CurrentVersion.ToString(3)));
                return;
            }
            if (installed)
            {
                Notice(Locale.Text("CliUpdateAvailable", asset.Version.ToString(3)));
                if (manual) Process.Start(new ProcessStartInfo("https://github.com/mertioz/passload/releases") { UseShellExecute = true });
                return;
            }
            var script = Path.Combine(folder, "install.py");
            var start = File.Exists(script) && File.Exists(Path.Combine(folder,"desktop-version"))
                ? new ProcessStartInfo("/usr/bin/python3") { ArgumentList = { "-IB", script, "--update" } }
                : new ProcessStartInfo(executable) { ArgumentList = { "--check-update" } };
            using var process = Process.Start(start)!;
            await process.WaitForExitAsync(_lifetime.Token);
            if (process.ExitCode != 0) throw new IOException();
            Notice(Locale.Text("CliUpdateNextLaunch", asset.Version.ToString(3)));
        }
        catch (Exception) { if (manual && !_closing) Notice(Locale.Text("UpdateCheckFailed"), true); }
        finally { _checking = false; CheckUpdateButton.IsEnabled = true; }
    }
}
