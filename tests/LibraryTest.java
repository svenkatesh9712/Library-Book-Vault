import java.util.concurrent.*;

public class LibraryTest {
    public static void main(String[] args) throws Exception {
        // Use a temporary database to keep test records separate from the real catalog.
        String schema="shelfwise_"+System.currentTimeMillis();
        try(var a=new Library(schema);var b=new Library(schema)) {
            try {
                a.register("admin","Password1",true);
                for(String s:new String[]{"sam","lee","tom"}) a.register(s,"Password2",false);
                assert a.login("admin","Password1").admin();
                assert !a.login("sam","Password2").admin();
                try { a.login("lee","bad"); throw new AssertionError(); }
                catch(IllegalArgumentException expected) {}
                a.save(0,"Java","Author",1);
                a.save(0,"Algorithms","Author",2);
                assert a.availableNow().size() == 2;
                assert Main.search(a.catalog().values(),"AUTHOR").get(0).id()==2;
                // Start two borrowers together to check that only one gets the last copy.
                var start=new CyclicBarrier(2);
                var race=CompletableFuture.runAsync(()->{
                    try { start.await(); b.borrow("lee",1); }
                    catch(Exception e) {throw new RuntimeException(e);}
                });
                start.await();
                a.borrow("sam",1);
                race.join();
                assert a.issued(1)==1 && a.queue(1).size()==1;
                assert !a.availableNow().containsKey(1);
                String next=a.queue(1).peek(), first=next.equals("sam")?"lee":"sam";
                assert a.borrow(first,1).startsWith("Already");
                assert a.archive(1).startsWith("Outstanding");
                assert a.giveBack(next,1).startsWith("No active");
                // Simulate a return three days late to check that the fine is Rs 6.
                a.update("UPDATE loans SET issued=CURDATE()-INTERVAL 17 DAY,due=CURDATE()-INTERVAL 3 DAY");
                assert a.giveBack(first,1).equals("Returned. Fine Rs 6");
                assert !a.availableNow().containsKey(1); // Returned, but still reserved.
                assert a.borrow("tom",1).endsWith("position 2");
                String confirmation = a.borrow(next,1);
                try (var p = a.prepare("SELECT due FROM loans WHERE student=? AND book=1 AND returned IS NULL", next);
                     var r = p.executeQuery()) {
                    assert r.next();
                    assert confirmation.equals("Issued \"Java\" for 14 days. Due on " + r.getDate("due") + ".");
                }
                System.out.println(confirmation);
                Main.history(a,a.login("admin","Password1"));
                assert a.giveBack(next,1).endsWith("Rs 0");
                assert a.availableNow().containsKey(2);
                assert !a.availableNow().containsKey(1);
                a.save(2,"DSA","Author",3);
                assert b.catalog().get(2).copies()==3;
                a.archive(2);
                assert !b.catalog().containsKey(2);
                System.out.println("PASS: availability filter, roles, search, sort, CRUD, concurrent loans, queue, returns and fines");
            } finally { a.update("DROP DATABASE "+schema); }
        }
    }
}
