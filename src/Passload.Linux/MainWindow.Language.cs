namespace Passload.Linux;

public partial class MainWindow
{
    private bool _selectingLanguage;

    private void SelectLanguage()
    {
        _selectingLanguage = true;
        try
        {
            LanguagePicker.Items.Clear();
            LanguagePicker.Items.Add(new ComboBoxItem { Content = Locale.Text("SystemLanguage") });
            foreach (var locale in Locale.Supported)
                LanguagePicker.Items.Add(new ComboBoxItem { Content = locale.NativeName, Tag = locale.Name });
            var saved = Locale.Match(_settings.Language)?.Name;
            LanguagePicker.SelectedItem = LanguagePicker.Items.Cast<ComboBoxItem>()
                .First(item => Equals(item.Tag, saved));
        }
        finally { _selectingLanguage = false; }
    }

    private void LanguageChanged(object? sender, SelectionChangedEventArgs e)
    {
        if (_selectingLanguage || LanguagePicker.SelectedItem is not ComboBoxItem choice) return;
        var next = _settings with { Language = (string?)choice.Tag };
        if (next == _settings) return;
        try { next.Write(); }
        catch (Exception ex) { Dispatcher.UIThread.Post(SelectLanguage); Notice(Friendly(ex), true); return; }

        _settings = next;
        ((App)Application.Current!).Apply(next);
        CreateButton.Content = Locale.Text("CreateLink");
        UpdateTrayMenu();
        if (LanguagePicker.Items[0] is ComboBoxItem system) system.Content = Locale.Text("SystemLanguage");
        NoticeBox.IsVisible = false;
        _lastLinks = null;
        UpdateDraft();
        RefreshLinks();
        RefreshIncoming();
        if (DevicesPage.IsVisible) RenderDevices();
        if (_receiveMessageKey is { } key) DownloadText.Text = Locale.Text(key);
        DisplayNetwork();
    }
}
