# ShelfWise | Campus Library

A Java console application for students and librarians. It uses MySQL and JDBC for accounts, books, loans and reservations.

## First run on Windows

1. Install a JDK (17 or newer) with java and javac on PATH. Install MySQL Server 8.0 at its default location under Program Files. The JDBC driver and license are included.
2. Extract the entire ZIP into a writable folder. Open the ShelfWise folder and double-click run.cmd. For VS Code, open the folder containing schema.sql, install Extension Pack for Java and click Run above main in src/Launcher.java.
3. Create a librarian account when prompted. Use letters, numbers or underscores in the username and at least eight characters in the password. Choose 1 to sign in or 2 to create a student account.
4. Use 0 to sign out and 0 again to exit. Keep local-db private. It contains your records and the generated database password. Never share this folder.

## Try the availability filter

Sign in as a student. Choose 3 to see all titles with a free copy and no waiting list. Use 5 to borrow the single copy of The Pragmatic Programmer. Choose 3 again and the book disappears. Use 6 to return it. If no one is waiting it reappears. With a queue, the next student must sign in and use 5 to claim the copy.

Both roles can browse (1), search (2), filter (3) and check loan history and reservations (4). Librarians use 5 through 8 to add, edit, archive and view statistics. Students use 5 through 7 to borrow, return and leave a queue. Each loan lasts 14 days. Overdue returns cost Rs 2 per day.

## Database and tests

Launcher starts a local project instance at 127.0.0.1 on port 13326 with schema shelfwise. Leave the app running when inspecting it through MySQL Workbench. The regular MySQL service can keep using port 3306. Use one instance of this app at a time.

With the app closed, run 'run.cmd test' from Command Prompt in the extracted project folder. The checks use an isolated temporary schema and include availability, concurrent borrowing, queue order and late fines.
