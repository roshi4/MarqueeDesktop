import java.awt.*;
import javax.swing.*;
import java.nio.file.*;
import java.util.concurrent.atomic.*;
import com.nuvio.app.features.player.desktop.*;
public class PreviewCheck {
    static JFrame frame;
    static Canvas canvas;
    static long hwnd;
    static void require(boolean b,String why) {
        if(!b)throw new IllegalStateException(why);
    }
    public static void main(String[] args) {
        int exit=1;
        try { check();exit=0; }
        catch(Throwable t){t.printStackTrace();}
        finally{System.exit(exit);}
    }
    static void check() throws Exception {
        System.out.println("Headless: "+GraphicsEnvironment.isHeadless());
        SwingUtilities.invokeAndWait(()->{
            frame=new JFrame("Marquee local WebView2 smoke test");
            canvas=new Canvas();
            frame.add(canvas);
            frame.setBounds(40,40,560,360);
            frame.setVisible(true);
            frame.toFront();
            hwnd=AwtNativeViewResolver.INSTANCE.resolveNativeViewPointer(canvas);
        });
        require(hwnd!=0,"AWT child handle missing");
        Path dir=Files.createTempDirectory("preview-check");
        Files.writeString(dir.resolve("index.html"),"""
        <!doctype html><body style="background:#03565a;color:white;font:28px sans-serif">
        <p>Marquee WebView2 test</p><output></output>
        <script>
        let time=0;
        const send=s=>window.chrome.webview.postMessage(s);
        send("playing");
        setInterval(()=>{time+=100;document.querySelector("output").textContent=time;send("t"+time)},100);
        </script></body>
        """);
        var session=new MarqueeWebSession();
        session.setSurface(canvas);
        var error=new AtomicReference<Throwable>();
        Thread worker=new Thread(()->{
            try{NativePlayerBridge.INSTANCE.marqueeWeb(hwnd,dir.toString(),session,0);}
            catch(Throwable t){error.set(t);}
        });
        worker.start();
        try {
            for(int n=0;n<350 && worker.isAlive() && session.status>=0 && session.position<500;n++)Thread.sleep(100);
            if(error.get()!=null)throw new RuntimeException(error.get());
            System.out.println("WebView2 status="+session.status+" time="+session.position);
            require(session.status==1 && session.position>=500,"Test page failed to advance");
            Robot robot=new Robot();
            Point p=canvas.getLocationOnScreen();
            int previous=session.position;
            int hits=0;
            for(int n=0;n<18;n++){
                int width=n%2==0?720:560;
                SwingUtilities.invokeAndWait(()->frame.setSize(width,360));
                robot.mouseMove(p.x+55+21*n,p.y+140);
                Thread.sleep(300);
                if(session.containsPointer())hits++;
                require(session.position>=previous,"Embedded page restarted during resize");
                previous=session.position;
            }
            robot.mouseMove(3,3);
            Thread.sleep(350);
            System.out.println("Pointer checks inside="+hits+"/18, outside="+!session.containsPointer()+", final time="+session.position);
            require(hits>=16 && !session.containsPointer(),"Pointer tracking unavailable or inaccurate");
            require(session.position>3000 && worker.isAlive(),"Player stopped updating");
        } finally {
            session.stopped=true;
            worker.join(5000);
            SwingUtilities.invokeAndWait(()->frame.dispose());
        }
        require(!worker.isAlive(),"Browser did not stop");
        System.out.println("PASS: packaged JNI bridge, WebView2 events, pointer tracking, resize and teardown");
    }
}
