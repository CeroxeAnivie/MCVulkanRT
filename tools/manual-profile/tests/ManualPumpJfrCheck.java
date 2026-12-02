import java.nio.file.Path;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;
import top.ceroxe.mcvulkanrt.bridge.FrameDeliveryJfrFixture;
import top.ceroxe.mcvulkanrt.manualprofile.ManualFrameEvent;
import top.ceroxe.mcvulkanrt.manualprofile.ManualPumpTiming;
import static top.ceroxe.mcvulkanrt.manualprofile.ManualPumpTiming.Family.*;

/** Record through the real event type and accumulator, without a client or a window. */
class ManualPumpJfrCheck {
    private static void render(long ordinal) {
        ManualFrameEvent frame = ManualPumpTiming.takeFrame();
        frame.ordinal = ordinal;
        frame.inWorld = frame.focused = true;
        frame.cpuStart = System.nanoTime();
        frame.begin();
        frame.cpuEnd = System.nanoTime();
        frame.commit();
        ManualPumpTiming.afterRender(ordinal);
    }

    public static void main(String[] args) throws Exception {
        FrameDeliveryJfrFixture.enable();
        try (var recording = new Recording(Configuration.getConfiguration("profile"))) {
            recording.start();
            render(4543);
            FrameDeliveryJfrFixture.record();
            var gap = ManualPumpTiming.gap();
            gap.tickReturn = System.nanoTime();
            ManualPumpTiming.beginPoll(gap);
            ManualPumpTiming.enterCallback(WINDOW, "onFramebufferResize");
            ManualPumpTiming.enterCallback(MOUSE, "cursorPos");
            ManualPumpTiming.leaveCallback();
            ManualPumpTiming.leaveCallback();
            Thread.ofPlatform().start(() -> {
                ManualPumpTiming.enterCallback(KEYBOARD, "otherThread");
                ManualPumpTiming.leaveCallback();
            }).join();
            Thread.sleep(250); // Allows the optional Win32 observer to see an in-flight poll.
            ManualPumpTiming.endPoll(gap);
            ManualPumpTiming.enterCallback(KEYBOARD, "outsidePoll");
            ManualPumpTiming.leaveCallback();
            gap.tickEntry = System.nanoTime();
            gap.packetsStart = gap.packetsEnd = gap.tasksEnd = System.nanoTime();
            gap.clientTicks = 1;
            gap.soundStart = gap.mouseStart = gap.mouseEnd = System.nanoTime();
            render(4544);

            // A loading-screen render can occur before an outer poll returns.
            var split = ManualPumpTiming.gap();
            ManualPumpTiming.beginPoll(split);
            render(4545);
            ManualPumpTiming.endPoll(split);
            render(4546);
            recording.stop();
            recording.dump(Path.of(args[0]));
        }
    }
}
