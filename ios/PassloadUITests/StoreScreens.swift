import XCTest

final class StoreScreens: XCTestCase {
    func testLanguageAndThemeSettings() {
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()

        for (language, settings, send) in [
            ("Français", "Paramètres", "Envoyer"), ("Deutsch", "Einstellungen", "Senden"),
            ("Español", "Ajustes", "Enviar"), ("日本語", "設定", "送信"),
            ("简体中文", "设置", "发送"), ("English", "Settings", "Send")
        ] {
            app.buttons["open-settings"].firstMatch.tap()
            choose(language, from: "language-picker", in: app)
            XCTAssertTrue(app.navigationBars[settings].waitForExistence(timeout: 5))
            app.buttons["close-settings"].tap()
            XCTAssertTrue(app.navigationBars[send].waitForExistence(timeout: 5))
        }

        app.buttons["open-settings"].firstMatch.tap()
        choose("Night", from: "theme-picker", in: app)
        let theme = app.descendants(matching: .any)["theme-picker"].firstMatch
        XCTAssertTrue(theme.label.contains("Night") || (theme.value as? String) == "Night")
        save("settings-night", app: app)
        choose("Day", from: "theme-picker", in: app)
        XCTAssertTrue(theme.label.contains("Day") || (theme.value as? String) == "Day")
        save("settings-day", app: app)
        choose("System language", from: "language-picker", in: app)
        app.buttons["close-settings"].tap()
    }

    func testStoreScreens() {
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(fr)", "-AppleLocale", "fr_FR"]
        app.launch()
        XCTAssertTrue(app.buttons["Ajouter des fichiers"].firstMatch.exists || app.navigationBars["Envoyer"].exists)
        save("01-envoyer", app: app)
        app.tabBars.buttons["PC"].tap()
        XCTAssertTrue(app.navigationBars["Mon ordinateur"].exists)
        save("02-ordinateur", app: app)
        app.tabBars.buttons["Recevoir"].tap()
        XCTAssertTrue(app.navigationBars["Recevoir"].exists)
        save("03-recevoir", app: app)
    }

    private func choose(_ label: String, from identifier: String, in app: XCUIApplication) {
        app.descendants(matching: .any)[identifier].firstMatch.tap()
        app.buttons[label].firstMatch.tap()
    }

    private func save(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
