namespace Passload.Linux;

public partial class MainWindow
{
    private Uri? _routerPage;
    private void RefreshNetwork(object? sender, RoutedEventArgs e) => DisplayNetwork();

    private void DisplayNetwork()
    {
        try
        {
            var info = NetworkInfo.Read();
            LocalAddressText.Text = info.LanAddress is { } lan ? $"{Locale.Text("ForwardingDestination")}     {lan}  ·  TCP {_sharing.LocalPort ?? _settings.Port}" : Locale.Text("NoLanAddress");
            IPv6Text.Text = info.PublicV6 is null ? Locale.Text("NoPublicIpv6") : $"{Locale.Text("PublicIpv6Found")}     {info.PublicV6}";
            var gateway = info.Gateways.FirstOrDefault(g => g.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(g));
            _routerPage = gateway is null ? null : new UriBuilder("http", gateway.ToString()).Uri;
            RouterButton.IsEnabled = _routerPage is not null;
        }
        catch (Exception ex) { Notice(Friendly(ex), true); }
    }

    private void OpenRouter(object? sender, RoutedEventArgs e)
    {
        if (_routerPage is null) return;
        try { Process.Start(new ProcessStartInfo(_routerPage.AbsoluteUri) { UseShellExecute = true }); }
        catch (Exception ex) { Notice(Friendly(ex), true); }
    }

    private Settings ReadSettings()
    {
        if (!int.TryParse(PortInput.Text, out var port) || port is < 1024 or > 65535)
            throw new FormatException(Locale.Text("InvalidPort"));
        var manual = (ManualInput.Text ?? "").Trim();
        NetworkInfo.ManualOrigin(manual, port);
        var next = _settings with { Port = port, Manual = manual, PublicHost = NetworkInfo.NormalizePublicHost(PublicHostInput.Text) };
        if ((_sharing.Active.Length > 0 || _creating) && next != _settings)
            throw new InvalidOperationException(Locale.Text("SettingsBusy"));
        return next;
    }

    private void SaveNetwork(object? sender, RoutedEventArgs e)
    {
        try
        {
            var next = ReadSettings();
            next.Write();
            _settings = next;
            DisplayNetwork();
            Notice(Locale.Text("NetworkSettingsSaved"));
        }
        catch (Exception ex) { Notice(Friendly(ex), true); }
    }

}
