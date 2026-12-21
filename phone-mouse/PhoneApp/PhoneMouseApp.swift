import SwiftUI

@main
struct PhoneMouseApp: App {
    @StateObject private var controller = PhoneController()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            VStack(spacing: 28) {
                Text("PhoneMouse").font(.largeTitle.bold())
                Label(controller.linkText, systemImage: controller.isConnected ? "checkmark.circle.fill" : "antenna.radiowaves.left.and.right")
                    .foregroundStyle(controller.isConnected ? .green : .secondary)
                    .multilineTextAlignment(.center)
                Text("\(controller.packetRate) 包/秒")
                    .font(.title.monospacedDigit())
                    .accessibilityLabel("发送速率，每秒 \(controller.packetRate) 包")
                Button(controller.isRunning ? "暂停" : "开始") { controller.toggle() }
                    .font(.largeTitle.bold())
                    .frame(maxWidth: .infinity, minHeight: 140)
                    .background(controller.isRunning ? Color.orange : Color.accentColor, in: RoundedRectangle(cornerRadius: 24))
                    .foregroundStyle(.white)
                    .disabled(!controller.isConnected && !controller.isRunning)
                    .opacity(!controller.isConnected && !controller.isRunning ? 0.4 : 1)
                Text("屏幕朝向自己，转动手机控制光标。\n请在 Mac 菜单栏开启“控制光标”。")
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                if let error = controller.errorText {
                    Text(error).foregroundStyle(.red).multilineTextAlignment(.center)
                }
            }
            .padding(28)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color(uiColor: .systemGroupedBackground))
            .onChange(of: scenePhase, initial: true) { _, phase in
                controller.setForeground(phase == .active)
            }
        }
    }
}
