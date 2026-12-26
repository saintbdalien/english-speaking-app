import SwiftUI
import Tutor

@main
struct TutorApp: App {
    var body: some Scene {
        WindowGroup {
            SharedScreen().ignoresSafeArea()
        }
    }
}

private struct SharedScreen: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.mainViewController()
    }

    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}
