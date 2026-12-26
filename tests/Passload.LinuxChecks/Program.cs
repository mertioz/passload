using Avalonia;
using Avalonia.Controls;
using Avalonia.Headless;
using Avalonia.Interactivity;
using Avalonia.Threading;
using Avalonia.VisualTree;
using Passload.Linux;
using Passload.Core;

var output = Directory.CreateDirectory(args[0]).FullName;
var home = Directory.CreateTempSubdirectory("passload-test-");
Environment.SetEnvironmentVariable("XDG_CONFIG_HOME", home.FullName);
Environment.SetEnvironmentVariable("XDG_DATA_HOME", home.FullName);
Environment.SetEnvironmentVariable("HOME", home.FullName);
System.Globalization.CultureInfo.CurrentUICulture = new("fr-FR");
AppBuilder.Configure<App>().UseSkia().UseHeadless(new AvaloniaHeadlessPlatformOptions { UseHeadlessDrawing = false })
    .SetupWithoutStarting();
var devices = new DeviceInbox(home.FullName, home.FullName, null, 0);
var window = new MainWindow(new DownloadHistory(), devices);
T Get<T>(string name) where T : Control => window.FindControl<T>(name) ?? throw new Exception(name);
void Pump(int milliseconds = 80)
{
    var time = System.Diagnostics.Stopwatch.StartNew();
    do { Dispatcher.UIThread.RunJobs(); Thread.Sleep(10); } while (time.ElapsedMilliseconds < milliseconds);
}
void Check(bool ok, string description)
{
    if (!ok) throw new Exception(description + " " + Get<TextBlock>("NoticeText").Text);
    Console.WriteLine("OK " + description);
}
void Select(string name)
{
    Get<RadioButton>(name + "Nav").IsChecked = true;
    Pump();
    Check(Get<StackPanel>((name == "Net" ? "Network" : name) + "Page").IsVisible, name);
}
void Capture(string name)
{
    Pump();
    using var image = window.CaptureRenderedFrame() ?? throw new Exception("No render");
    image.Save(Path.Combine(output, name + ".png"));
}
void Click(Button button) => button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
window.Show();
Capture("send");
Select("Receive");
Capture("receive");
Select("Links");
Capture("links");
Select("Devices");
Capture("devices");
Select("Net");
Capture("settings");
Get<ComboBox>("ThemePicker").SelectedIndex = 1;
window.GetVisualDescendants().OfType<Expander>().First().IsExpanded = true;
Pump(350);
Capture("advanced");
Check(File.Exists(Path.Combine(home.FullName,"passload/settings.json")), "saved preferences");
Get<ComboBox>("LanguagePicker").SelectedIndex = 1;
Pump();
Check(Get<RadioButton>("SendNav").Content?.ToString() == "Send", "change language");
Get<ComboBox>("LanguagePicker").SelectedIndex = 2;
Select("Send");
Capture("night");
Get<ComboBox>("ThemePicker").SelectedIndex = 0;
var path = Path.Combine(home.FullName, "Essai de transfert.txt");
File.WriteAllText(path, "Passload");
window.ActivateArgs(["--desktop", path]);
Get<ComboBox>("ConnectionMode").SelectedIndex = 1;
Capture("selection");
Click(Get<Button>("CreateButton"));
for (int i = 0; i < 100 && !Get<StackPanel>("LinksPage").IsVisible; i++) Pump(100);
Check(Get<StackPanel>("LinksPage").IsVisible, "create private share");
var panel = Get<StackPanel>("LinkCards");
Button FindAction(string text) => panel.GetVisualDescendants().OfType<Button>().First(b => b.Content?.ToString() == text);
Click(FindAction("Ouvrir ici"));
for (int i = 0; i < 100 && !Get<Border>("IncomingCard").IsVisible; i++) Pump(100);
Check(Get<Border>("IncomingCard").IsVisible, "inspect own link");
Capture("manifest");
window.Close();
Pump();
Check(!window.IsVisible, "keep active share in background");
window.Reopen();
Select("Links");
Click(FindAction("Arrêter le partage"));
Pump(500);
Check(!panel.GetVisualDescendants().OfType<TextBox>().Any(), "share revoked");
Select("Devices");
Click(Get<Button>("PairButton"));
Pump();
Check(devices.Invitation?.Code.Length == 16 &&
    Get<StackPanel>("DeviceCards").GetVisualDescendants().OfType<Image>().Any(i => i.Source != null), "pairing code and QR");
var quit = window.QuitAsync();
for (int i = 0; i < 50 && !quit.IsCompleted; i++) Pump();
quit.GetAwaiter().GetResult();
Pump();
home.Delete(true);
