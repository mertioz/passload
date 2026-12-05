import XCTest

final class StoreScreens: XCTestCase {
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

    private func save(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
