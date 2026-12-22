// The stand-in app for the service host checks (installer\test\service-host.tests.ps1). It prints what it was given
// and reacts to Ctrl+C like the real app: Java runs its shutdown hooks.
//   java ServiceChild.java run          prints its setup, then waits; Ctrl+C ends it gracefully
//   java ServiceChild.java crash <n>    prints its setup, then exits on its own with code n
//   java ServiceChild.java chatty <n>   prints n numbered lines of about 110 bytes, then waits
//   java ServiceChild.java bytes        writes the UTF-8 bytes of "héllo ✓" and a CR LF, then waits
//   java ServiceChild.java stubborn     hangs on Ctrl+C, so the host has to end it after the stop timeout
//   java ServiceChild.java oom          runs out of memory on a worker thread while the main one waits, as a server
//                                       would: without -XX:+ExitOnOutOfMemoryError it keeps running, half broken
import java.nio.charset.StandardCharsets;

public class ServiceChild {
    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "run";
        System.out.println("child started: mode=" + mode + " port=" + System.getenv("PORT") + " dir="
                + System.getProperty("user.dir"));
        System.err.println("child stderr line");
        System.out.flush();
        switch (mode) {
            case "crash" -> System.exit(Integer.parseInt(args[1]));
            case "chatty" -> {
                int lines = Integer.parseInt(args[1]);
                for (int i = 0; i < lines; i++) {
                    System.out.println("line " + i + " " + "x".repeat(100));
                }
                System.out.flush();
            }
            case "oom" -> {
                Thread worker = new Thread(() -> {
                    java.util.List<byte[]> held = new java.util.ArrayList<>();
                    while (true) {
                        held.add(new byte[1 << 20]);
                    }
                }, "worker");
                worker.start();
            }
            case "bytes" -> {
                System.out.write("héllo ✓\r\n".getBytes(StandardCharsets.UTF_8));
                System.out.flush();
            }
            default -> { }
        }
        if (mode.equals("stubborn")) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    Thread.sleep(600_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        } else {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println("child stopping gracefully");
                System.out.flush();
            }));
        }
        System.out.println("child ready");
        System.out.flush();
        Thread.sleep(Long.MAX_VALUE);
    }
}
