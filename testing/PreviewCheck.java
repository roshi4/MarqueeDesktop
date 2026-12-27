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
        var session=new MarqueeWebSession();
        session.gain=40;
        var page=java.util.Arrays.stream(MarqueeWebSession.class.getDeclaredMethods())
                .filter(m->m.getName().startsWith("html") && m.getParameterCount()==4)
                .findFirst().orElseThrow();
        page.setAccessible(true);
        String auto=(String)page.invoke(session,"abcdefghijk",0L,false,40);
        String manual=(String)page.invoke(session,"abcdefghijk",0L,true,40);
        require(auto.contains("controls:0") && manual.contains("controls:1"),"Incorrect controls");
        int src=auto.indexOf("<script src=");
        require(src>0,"Missing player script");
        // Use the production player HTML and substitute a local fake player for YouTube.
        Files.writeString(dir.resolve("index.html"),auto.substring(0,src)+"""
        <script>
        const YT={Player:class{
            constructor(id,opts){this.opts=opts;this.start=performance.now()}
            setVolume(n){this.volume=n}
            unMute(){this.muted=false}
            mute(){this.muted=true}
            playVideo(){
              if(this.volume!==40||this.opts.playerVars.controls!==0){send('error');return}
              if(!this.muted){this.opts.events.onAutoplayBlocked({target:this});return}
              this.opts.events.onPlaybackQualityChange({data:'hd1080'});
              this.opts.events.onStateChange({data:1});
            }
            getPlayerState(){return 1}
            getCurrentTime(){return (performance.now()-this.start)/1000}
        }};
        onYouTubeIframeAPIReady();
        player.opts.events.onReady({target:player});
        </script>
        """);
        session.setSurface(canvas);
        var error=new AtomicReference<Throwable>();
        Thread worker=new Thread(()->{
            try{NativePlayerBridge.INSTANCE.marqueeWeb(hwnd,dir.toString(),session,40);}
            catch(Throwable t){error.set(t);}
        });
        worker.start();
        try {
            for(int n=0;n<350 && worker.isAlive() && session.status>=0 && session.position<500;n++)Thread.sleep(100);
            if(error.get()!=null)throw new RuntimeException(error.get());
            System.out.println("WebView2 status="+session.status+" time="+session.position);
            require(session.status==1 && session.position>=500,"Test page failed to advance");
            require(session.quality==1080 && session.audioBlocked,"Missing simulated quality or audio event");
            System.out.println("PASS: packaged preview controls and simulated 1080p, audio blocking and muted retry");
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
