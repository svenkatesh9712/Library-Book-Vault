import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.security.*;
import javax.crypto.*;
import javax.crypto.spec.*;

// Manages accounts, books and loans using one JDBC connection per Library object.
class Library implements AutoCloseable {
    final Connection db;
    // Connect to MySQL, select the database and create any missing tables.
    Library(String schema) throws Exception {
        if (!schema.matches("shelfwise(_[0-9]+)?")) throw new IllegalArgumentException();
        db = DriverManager.getConnection("jdbc:mysql://127.0.0.1:13326/?sslMode=REQUIRED",
                "root", System.getenv("LIB_PASSWORD"));
        try (var s = db.createStatement()) {
            s.execute("CREATE DATABASE IF NOT EXISTS " + schema);
        }
        db.setCatalog(schema);
        try (var s = db.createStatement()) {
            for (String sql : Files.readString(Path.of("schema.sql")).split(";"))
                if (!sql.isBlank()) s.execute(sql);
        }
    }
    public void close() throws SQLException { db.close(); }

    // Bind each value to a ? placeholder so user input stays separate from SQL.
    PreparedStatement prepare(String sql, Object... args) throws SQLException {
        var p = db.prepareStatement(sql);
        for (int i=0; i<args.length; i++) p.setObject(i+1,args[i]);
        return p;
    }
    // Return the number of rows affected by an insert, update or delete.
    int update(String sql, Object... args) throws SQLException {
        try (var p = prepare(sql,args)) { return p.executeUpdate(); }
    }
    // Read one integer, for example the number of active loans.
    int number(String sql, Object... args) throws SQLException {
        try (var p = prepare(sql,args); var r = p.executeQuery()) {
            return r.next() ? r.getInt(1) : 0;
        }
    }
    // The menu uses the admin flag to choose the actions available after login.
    record User(String name, boolean admin) {}
    // PBKDF2 combines the password and salt to produce the value stored for login.
    byte[] hash(String password, byte[] salt) throws Exception {
        var spec = new PBEKeySpec(password.toCharArray(),salt,600000,256);
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
    }
    void register(String name, String password, boolean admin) throws Exception {
        if (!name.matches("[A-Za-z0-9_]{1,50}") || password.length()<8)
            throw new IllegalArgumentException("Use letters, digits or _ for name and 8+ password characters.");
        if (admin && number("SELECT COUNT(*) FROM users")>0)
            throw new IllegalArgumentException("Admin already configured.");
        // Give each account a random salt so identical passwords produce different hashes.
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        update("INSERT INTO users VALUES(?,?,?,?)",name,salt,hash(password,salt),admin);
    }
    // Hash the entered password with the saved salt and compare it with the saved hash.
    User login(String name, String password) throws Exception {
        try (var p=prepare("SELECT * FROM users WHERE name=?",name); var r=p.executeQuery()) {
            if (r.next() && MessageDigest.isEqual(r.getBytes("digest"),hash(password,r.getBytes("salt"))))
                return new User(r.getString("name"),r.getBoolean("admin"));
            throw new IllegalArgumentException("Invalid login.");
        }
    }

    record Book(int id,String title,String author,int available,int copies) {
        public String toString() {
            return "%4d  %-32s  %-24s  %d/%d".formatted(id,title,author,available,copies);
        }
    }
    // Index books by ID in a HashMap. Free copies equal total copies minus active loans.
    Map<Integer,Book> catalog() throws SQLException {
        var books = new HashMap<Integer,Book>();
        try (var p=prepare("""
            SELECT b.*, copies-(SELECT COUNT(*) FROM loans WHERE book=b.id AND returned IS NULL) AS free
            FROM books b WHERE archived=0
            """); var r=p.executeQuery()) {
            while (r.next()) {
                var b=new Book(r.getInt("id"),r.getString("title"),r.getString("author"),
                        r.getInt("free"),r.getInt("copies"));
                books.put(b.id(),b);
            }
        }
        return books;
    }
    // A returned copy may still be reserved for the first student in the queue.
    Map<Integer,Book> availableNow() throws SQLException {
        var books = catalog();
        books.values().removeIf(book -> book.available() <= 0);
        try (var p = prepare("SELECT DISTINCT book FROM waiting"); var rows = p.executeQuery()) {
            while (rows.next()) books.remove(rows.getInt("book"));
        }
        return books;
    }

    interface Operation { String perform() throws SQLException; }

    // Serialize changes to the same book, including reservations and inventory edits.
    String locked(int id,Operation action) throws SQLException {
        db.setAutoCommit(false);
        try {
            // Lock this book until commit or rollback so two borrowers cannot take the last copy.
            if (number("SELECT id FROM books WHERE id=? AND archived=0 FOR UPDATE",id)==0)
                throw new IllegalArgumentException("Unknown book ID.");
            String result=action.perform();
            db.commit();
            return result;
        } catch (SQLException | RuntimeException ex) {
            // Undo all changes in this transaction if any step fails.
            db.rollback();
            throw ex;
        } finally { db.setAutoCommit(true); }
    }
    int issued(int id) throws SQLException {
        return number("SELECT COUNT(*) FROM loans WHERE book=? AND returned IS NULL",id);
    }
    // Load reservations in ticket order so the first student to join is served first.
    Queue<String> queue(int id) throws SQLException {
        Queue<String> q=new ArrayDeque<>();
        try (var p=prepare("SELECT student FROM waiting WHERE book=? ORDER BY ticket",id);
             var r=p.executeQuery()) {
            while(r.next()) q.add(r.getString(1));
        }
        return q;
    }
    String borrow(String student,int id) throws SQLException {
        return locked(id,()->{
            if (number("SELECT COUNT(*) FROM loans WHERE student=? AND book=? AND returned IS NULL",student,id)>0)
                return "Already borrowed.";
            var q=queue(id);
            int free=number("SELECT copies FROM books WHERE id=?",id)-issued(id);
            // Only the student at the front of a nonempty queue can claim an available copy.
            if (free<=0 || (!q.isEmpty() && !student.equals(q.peek()))) {
                if (!q.contains(student)) {
                    update("INSERT INTO waiting(student,book) VALUES(?,?)",student,id);
                    q.add(student);
                }
                return "Waitlist position " + (new ArrayList<>(q).indexOf(student)+1);
            }
            // Remove the reservation and issue the 14-day loan in the same transaction.
            update("DELETE FROM waiting WHERE student=? AND book=?",student,id);
            update("INSERT INTO loans(student,book,issued,due) VALUES(?,?,CURDATE(),CURDATE()+INTERVAL 14 DAY)",student,id);
            // Show the title and the actual due date saved for this loan.
            String sql = "SELECT b.title, l.due FROM loans l JOIN books b ON b.id = l.book "
                       + "WHERE l.student = ? AND l.book = ? AND l.returned IS NULL";
            try (var p = prepare(sql, student, id); var r = p.executeQuery()) {
                if (!r.next()) throw new SQLException("Could not confirm the loan.");
                return "Issued \"" + r.getString("title") + "\" for 14 days. Due on " + r.getDate("due") + ".";
            }
        });
    }
    String giveBack(String student,int id) throws SQLException {
        return locked(id,()->{
            int loan=number("SELECT id FROM loans WHERE student=? AND book=? AND returned IS NULL",student,id);
            if (loan==0) return "No active loan.";
            // Charge Rs 2 per late day. GREATEST keeps the fine at zero for early returns.
            update("UPDATE loans SET returned=CURDATE(), fine=2*GREATEST(0,DATEDIFF(CURDATE(),due)) WHERE id=?",loan);
            return "Returned. Fine Rs " + number("SELECT fine FROM loans WHERE id=?",loan);
        });
    }
    // ID 0 adds a new book. An existing ID updates that book and its copy count.
    String save(int id,String title,String author,int copies) throws SQLException {
        if(title.isBlank() || author.isBlank() || copies<1) throw new IllegalArgumentException("Check book details.");
        if(id==0) {
            update("INSERT INTO books(title,author,copies) VALUES(?,?,?)",title,author,copies);
            return "Added.";
        }
        return locked(id,()->{
            if(copies<issued(id)) return "Copies below active loan count.";
            update("UPDATE books SET title=?,author=?,copies=? WHERE id=?",title,author,copies,id);
            return "Updated.";
        });
    }
    // Hide the book from the catalog while keeping its past loan records.
    String archive(int id) throws SQLException {
        return locked(id,()->{
            if(issued(id)>0 || !queue(id).isEmpty()) return "Outstanding loans or reservations.";
            update("UPDATE books SET archived=1 WHERE id=?",id);
            return "Archived.";
        });
    }
}
