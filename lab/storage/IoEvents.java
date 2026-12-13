import java.nio.file.Path;
import jdk.jfr.consumer.RecordingFile;

/** Report durations and origin without exporting file names or unrelated application data. */
final class IoEvents {
    public static void main(String[] args) throws Exception {
        for (String input : args) {
            Path path = Path.of(input);
            String run = path.getParent().getFileName().toString();
            try (var stream = new RecordingFile(path)) {
                while (stream.hasMoreEvents()) {
                    var e = stream.readEvent();
                    String type = e.getEventType().getName();
                    boolean write = type.equals("jdk.FileWrite");
                    boolean file = write || type.equals("jdk.FileRead");
                    if (!file && !type.equals("jdk.GCPhasePause")) continue;
                    if (file && (e.getThread() == null || !"Server thread".equals(e.getThread().getJavaName()))) continue;
                    String source = file ? (write ? "otherWrite" : "read") : "gc";
                    if (write && e.getStackTrace() != null) {
                        boolean nbt = false, save = false, disconnect = false, log = false;
                        boolean onEnd = false, botTick = false, death = false;
                        for (var frame : e.getStackTrace().getFrames()) {
                            var method = frame.getMethod();
                            String owner = method.getType().getName();
                            nbt |= owner.equals("net.minecraft.nbt.NbtIo") && method.getName().equals("writeCompressed");
                            save |= owner.equals("net.minecraft.world.level.storage.PlayerDataStorage") && method.getName().equals("save");
                            disconnect |= owner.endsWith(".FakePlayer") && method.getName().contains("despawn");
                            onEnd |= owner.endsWith(".ServerTickEvents") && method.getName().contains("static");
                            botTick |= owner.endsWith(".BotManager") && method.getName().equals("tick");
                            death |= owner.endsWith(".BotManager") && method.getName().contains("onBotDied");
                            log |= owner.startsWith("org.apache.logging.log4j.");
                        }
                        if (nbt && save && disconnect && onEnd && botTick && death) source = "deathSave";
                        else if (nbt && save) source = disconnect ? "botSave" : "playerSave";
                        else if (log) source = "log";
                    }
                    var start = e.getStartTime();
                    System.out.println(run + " " + source + " " + (start.getEpochSecond() * 1_000_000_000L + start.getNano())
                            + " " + e.getDuration().toNanos() + " " + (write ? e.getLong("bytesWritten") : 0));
                }
            }
        }
    }
}
