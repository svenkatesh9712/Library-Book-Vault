import java.io.IOException;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

// Launcher starts MySQL before opening the library menu.
public class Launcher {
    public static void main(String[] args) throws Exception {
        Path data=Path.of("local-db").toAbsolutePath();
        Path key=data.resolve("password"), setup=data.resolve("setup.sql");
        String server=System.getenv("ProgramFiles")+"\\MySQL\\MySQL Server 8.0\\bin\\mysqld.exe";
        String dir="--datadir="+data;
        // Set up MySQL only once. Later runs reuse the books and accounts in local-db.
        if(!Files.exists(data)) {
            System.out.println("Preparing private database for the first run...");
            if(new ProcessBuilder(server,"--no-defaults",dir,"--initialize-insecure","--console")
                    .inheritIO().start().waitFor()!=0) throw new IOException("Initialization failed");
            // This password connects to MySQL. Library users choose their own passwords.
            String secret=UUID.randomUUID().toString();
            Files.writeString(key,secret);
            Files.writeString(setup,"ALTER USER 'root'@'localhost' IDENTIFIED BY '"+secret+"';\n");
        }
        String password=Files.readString(key).trim();
        // An earlier run may have left this project's MySQL server running.
        try (Connection existing = connect(password)) {
            if (existing != null) {
                verifyDatabase(existing, data);
                System.out.println("Connected to the running library database.");
                runApp(args, password);
                return;
            }
        }

        // Start a private server only when port 13326 is free.
        var options=new ArrayList<>(List.of(server,"--no-defaults",dir,"--bind-address=127.0.0.1",
                "--port=13326","--mysqlx=OFF","--skip-log-bin","--innodb-buffer-pool-size=64M"));
        if(Files.exists(setup)) options.add("--init-file="+setup);
        Process process=new ProcessBuilder(options).redirectErrorStream(true)
                .redirectOutput(data.resolve("startup.log").toFile()).start();
        try (Connection control = waitForServer(process, password)) {
            verifyDatabase(control, data);
            try {
                Files.deleteIfExists(setup);
                runApp(args, password);
            } finally {
                // Only shut down the server started by this launch.
                try (var statement = control.createStatement()) {
                    statement.execute("SHUTDOWN");
                }
            }
        } finally {
            if(!process.waitFor(15,TimeUnit.SECONDS)) process.destroy();
        }
    }

    static Connection connect(String password) throws SQLException {
        String url = "jdbc:mysql://127.0.0.1:13326/?sslMode=REQUIRED&connectTimeout=1000";
        try {
            return DriverManager.getConnection(url, "root", password);
        } catch (SQLException e) {
            // A refused connection means no server is listening. Keep other errors visible.
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause instanceof java.net.ConnectException) return null;
            }
            throw e;
        }
    }

    static Connection waitForServer(Process process, String password) throws Exception {
        for (int i = 0; i < 80; i++) {
            Thread.sleep(400);
            if (!process.isAlive()) throw new IOException("MySQL stopped during startup. Check local-db/*.err.");
            Connection connection = connect(password);
            if (connection != null) return connection;
        }
        throw new IOException("MySQL did not start in time. Check local-db/*.err.");
    }

    // Never use a different project's database, even if it uses the same port.
    static void verifyDatabase(Connection connection, Path data) throws Exception {
        try (var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT @@datadir")) {
            if (!result.next() || !Files.isSameFile(data, Path.of(result.getString(1)))) {
                throw new IOException("Port 13326 belongs to another MySQL database.");
            }
        }
    }

    static void runApp(String[] args, String password) throws Exception {
        String mainClass = args.length > 0 && args[0].equals("test") ? "LibraryTest" : "Main";
        var java = new ProcessBuilder("java", "-ea", "-cp", System.getProperty("java.class.path"), mainClass);
        java.environment().put("LIB_PASSWORD", password);
        if (java.inheritIO().start().waitFor() != 0) throw new IOException("App failed");
    }
}
