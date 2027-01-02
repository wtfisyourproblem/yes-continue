// xcode: set sdk=iOS

import SwiftUI
import UIKit
import AO3ReaderKit

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        IosAppLifecycleBridge.shared.onAppDidFinishLaunching()
        return true
    }
}

@main
struct YesContinueApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var appDelegate
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            ContentView()
                .ignoresSafeArea(.all)
                .onOpenURL { url in
                    IosAppLifecycleBridge.shared.onOpenFileUrl(url: url)
                }
        }
        .onChange(of: scenePhase) { newPhase in
            switch newPhase {
            case .background:
                IosAppLifecycleBridge.shared.onAppDidEnterBackground()
            case .active:
                IosAppLifecycleBridge.shared.onAppWillEnterForeground()
            default:
                break
            }
        }
    }
}
