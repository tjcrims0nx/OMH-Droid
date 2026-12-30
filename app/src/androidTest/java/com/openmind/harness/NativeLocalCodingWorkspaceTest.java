package com.openmind.harness;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.closeSoftKeyboard;
import static androidx.test.espresso.action.ViewActions.replaceText;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.Matchers.allOf;
import static org.junit.Assert.*;

/**
 * Exact installed Activity and actual Android Files picker; no workspace APIs are
 * invoked directly and no screenshots of the secure source screen are taken.
 * The fixture is deliberately restricted to the disposable test emulator.
 */
@RunWith(AndroidJUnit4.class)
public class NativeLocalCodingWorkspaceTest {
    static final Instrumentation INST = InstrumentationRegistry.getInstrumentation();
    static final Context CTX = INST.getTargetContext();
    static final UiDevice DEVICE = UiDevice.getInstance(INST);
    static final long WAIT = 15_000;

    static void requireDisposable() {
        assertTrue("Only the approved debug fixture can run this lane", BuildConfig.DEBUG);
        assertEquals("34 expected", 34, Build.VERSION.SDK_INT);
        assertEquals("Required controlled host fixture", "true", InstrumentationRegistry.getArguments().getString("mcpFixtureRequired"));
        assertTrue("Only a disposable Android virtual device", Build.HARDWARE.equals("ranchu") || Build.HARDWARE.equals("goldfish"));
    }

    static void until(String what, BooleanSupplier check) {
        long deadline = SystemClock.uptimeMillis() + WAIT;
        do {
            if (check.getAsBoolean()) return;
            SystemClock.sleep(80);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Timed out: " + what);
    }

    static <T> T ui(Activity activity, Function<Activity,T> f) {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        INST.runOnMainSync(() -> {
            try { result.set(f.apply(activity)); }
            catch (Throwable t) { error.set(t); }
        });
        if (error.get() != null) throw new AssertionError("Native view operation failed", error.get());
        return result.get();
    }

    static Button findButton(View root, String name) {
        if (root instanceof Button && name.contentEquals(((Button)root).getText()) && root.isShown())
            return (Button)root;
        if (root instanceof ViewGroup) for (int i=0;i<((ViewGroup)root).getChildCount();i++) {
            Button found=findButton(((ViewGroup)root).getChildAt(i),name);
            if (found!=null) return found;
        }
        return null;
    }

    static void press(Activity a,String name) {
        until("visible button " + name, () -> ui(a, x -> {
            Button b=findButton(x.getWindow().getDecorView(),name);
            if(b==null || !b.isEnabled()) return false;
            b.requestRectangleOnScreen(new Rect(0,0,b.getWidth(),b.getHeight()),true);
            Rect bounds=new Rect();
            return b.getGlobalVisibleRect(bounds) && !bounds.isEmpty();
        }));
        ui(a,x -> {
            Button b=findButton(x.getWindow().getDecorView(),name);
            assertNotNull(b);
            assertTrue(b.performClick());
            return null;
        });
        INST.waitForIdleSync();
    }

    static void dialogButton(String value) {
        onView(allOf(withText(value),isDisplayed())).inRoot(isDialog()).perform(click());
        INST.waitForIdleSync();
    }

    static void input(String value,String verb) {
        onView(allOf(isAssignableFrom(EditText.class),isDisplayed())).inRoot(isDialog())
            .perform(replaceText(value),closeSoftKeyboard());
        dialogButton(verb);
    }

    static EditText editor(Activity a) {
        EditText e=a.<View>findViewById(android.R.id.content).findViewWithTag(LocalWorkspaceActivity.EDITOR);
        assertNotNull("Actual workspace editor",e);
        return e;
    }

    static String draft(Activity a) {
        return ui(a,x -> editor(x).getText().toString());
    }

    static String status(Activity a) {
        return ui(a,x -> {
            TextView v=x.<View>findViewById(android.R.id.content).findViewWithTag(LocalWorkspaceActivity.STATUS);
            assertNotNull(v);return v.getText().toString();
        });
    }

    static void edit(Activity a,String value) {
        ui(a,x -> { editor(x).setText(value);return null; });
        INST.waitForIdleSync();
    }

    static void apply(Activity a,String value) {
        edit(a,value);press(a,"Review & apply");dialogButton("Apply");
    }

    static void createProject(Activity a,String name) {
        press(a,"+ Project");input(name,"Create");
    }

    static void createFile(Activity a,String relative) {
        press(a,"+ File");input(relative,"Create copy");
    }

    static String uniqueProject() {
        return "CI Workspace " + UUID.randomUUID();
    }

    static File projectHome(String name) {
        File root=new File(CTX.getNoBackupFilesDir(),"local-workspaces-v1");
        File[] directories=root.listFiles();
        assertNotNull("App-owned project root missing",directories);
        for(File directory: directories) {
            File label=new File(directory,"name.txt");
            if(!directory.getName().matches("[a-f0-9-]{36}") || !label.isFile()) continue;
            try {
                if(name.equals(new String(Files.readAllBytes(label.toPath()),StandardCharsets.UTF_8))) {
                    assertEquals(root.getCanonicalFile(),directory.getCanonicalFile().getParentFile());
                    return directory;
                }
            } catch(java.io.IOException e){throw new AssertionError(e);}
        }
        throw new AssertionError("Exact synthetic project not found");
    }

    static String saved(String name,String relative) {
        try {
            File tree=new File(projectHome(name),"files").getCanonicalFile();
            File f=new File(tree,relative).getCanonicalFile();
            assertTrue(f.toPath().startsWith(tree.toPath()));
            return new String(Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);
        } catch(java.io.IOException e){throw new AssertionError(e);}
    }

    static void deleteOwnFixture(String name) {
        File root=new File(CTX.getNoBackupFilesDir(),"local-workspaces-v1");
        File[] directories=root.listFiles();
        if(directories==null)return;
        for(File d:directories) {
            File label=new File(d,"name.txt");
            if(!d.getName().matches("[a-f0-9-]{36}")||!label.isFile())continue;
            try {
                if(!name.equals(new String(Files.readAllBytes(label.toPath()),StandardCharsets.UTF_8)))continue;
                assertTrue(name.startsWith("CI Workspace "));
                File canonical=d.getCanonicalFile();
                assertEquals(root.getCanonicalFile(),canonical.getParentFile());
                try (java.util.stream.Stream<java.nio.file.Path> paths=Files.walk(canonical.toPath())) {
                    java.nio.file.Path[] own=paths.sorted(java.util.Comparator.reverseOrder()).toArray(java.nio.file.Path[]::new);
                    for(java.nio.file.Path p:own)Files.delete(p);
                }
            }catch(java.io.IOException e){throw new AssertionError("Synthetic fixture cleanup",e);}
        }
    }

    /** Capture the real, internally started non-exported Activity. */
    static final class Visit implements AutoCloseable {
        final Application app=(Application)CTX.getApplicationContext();
        final AtomicReference<LocalWorkspaceActivity> current=new AtomicReference<>();
        final Application.ActivityLifecycleCallbacks lifecycle=new Application.ActivityLifecycleCallbacks(){
            @Override public void onActivityCreated(Activity a,Bundle b){}
            @Override public void onActivityStarted(Activity a){}
            @Override public void onActivityResumed(Activity a){if(a instanceof LocalWorkspaceActivity) current.set((LocalWorkspaceActivity)a);}
            @Override public void onActivityPaused(Activity a){}
            @Override public void onActivityStopped(Activity a){}
            @Override public void onActivitySaveInstanceState(Activity a,Bundle b){}
            @Override public void onActivityDestroyed(Activity a){}
        };
        Visit(){INST.runOnMainSync(()->app.registerActivityLifecycleCallbacks(lifecycle));}
        LocalWorkspaceActivity open(ActivityScenario<MainActivity> main) {
            current.set(null);
            AtomicReference<MainActivity> host=new AtomicReference<>();
            main.onActivity(host::set);
            until("main workspace navigation ready",()->ui(host.get(),a->{
                View v=a.getWindow().getDecorView().findViewWithTag(NativeChatScreen.TAG_COMPOSER);
                return v!=null&&v.isShown()&&v.getWidth()>0;
            }));
            boolean direct=ui(host.get(),a->{
                Button route=findButton(a.getWindow().getDecorView(),"Local coding workspace");
                if(route==null) return false;
                route.requestRectangleOnScreen(new Rect(0,0,route.getWidth(),route.getHeight()),true);
                Rect bounds=new Rect();
                return route.getGlobalVisibleRect(bounds)&&!bounds.isEmpty()&&route.performClick();
            });
            if(!direct) {
                ui(host.get(),a->{
                    View menu=a.getWindow().getDecorView().findViewWithTag(NativeChatScreen.TAG_MENU);
                    assertNotNull(menu);assertTrue(menu.isShown()&&menu.performClick());return null;
                });
                // A compact phone opens the list; a collapsed tablet opens the sidebar.
                UiObject2 route=DEVICE.wait(Until.findObject(By.text("Local coding workspace")),WAIT);
                assertNotNull("Visible local workspace route",route);route.click();
            }
            until("actual local Activity resumed",()->current.get()!=null&&ui(current.get(),a->a.hasWindowFocus()));
            LocalWorkspaceActivity actual=current.get();
            assertTrue(ui(actual,a->(a.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0));
            return actual;
        }
        @Override public void close(){
            LocalWorkspaceActivity a=current.get();
            if(a!=null)INST.runOnMainSync(()->{if(!a.isFinishing()&&!a.isDestroyed())a.finish();});
            INST.runOnMainSync(()->app.unregisterActivityLifecycleCallbacks(lifecycle));
        }
    }

    @Test public void editorImportsRealLocalDocumentAndReviewsAppliesUndoes() throws Exception {
        requireDisposable();
        final String project=uniqueProject(), filename="omh-native-"+UUID.randomUUID()+".json";
        final byte[] original="{\"value\":1}\n".getBytes(StandardCharsets.UTF_8);
        Uri uri=null;
        try {
            ContentValues values=new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME,filename);
            values.put(MediaStore.MediaColumns.MIME_TYPE,"application/json");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING,1);
            uri=CTX.getContentResolver().insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),values);
            assertNotNull("Create owned disposable Downloads fixture",uri);
            try(OutputStream out=CTX.getContentResolver().openOutputStream(uri,"w")){assertNotNull(out);out.write(original);}
            ContentValues ready=new ContentValues();ready.put(MediaStore.MediaColumns.IS_PENDING,0);
            assertEquals(1,CTX.getContentResolver().update(uri,ready,null,null));
            try(ActivityScenario<MainActivity> main=ActivityScenario.launch(MainActivity.class);Visit visit=new Visit()) {
                LocalWorkspaceActivity a=visit.open(main);
                createProject(a,project);
                press(a,"Import local text");
                // Real system Files picker, not a fabricated Activity result.
                UiObject2 selected=DEVICE.wait(Until.findObject(By.text(filename)),3000);
                if(selected==null){
                    UiObject2 roots=DEVICE.wait(Until.findObject(By.desc("Show roots")),WAIT);
                    assertNotNull("Open local Files roots",roots);roots.click();
                    UiObject2 downloads=DEVICE.wait(Until.findObject(By.text("Downloads")),WAIT);
                    assertNotNull("Visible Downloads root",downloads);downloads.click();
                    selected=DEVICE.wait(Until.findObject(By.text(filename)),WAIT);
                }
                assertNotNull("Actual synthetic local document visible",selected);selected.click();
                // Import is read on a real background thread, not an Espresso-idling resource.
                // Require the actual copy dialog to appear before touching it.
                assertNotNull("Real local copy dialog after source read",
                        DEVICE.wait(Until.findObject(By.text("Import local source copy")),WAIT));
                input(filename,"Create copy");
                until("Imported source opened",()->draft(a).equals(new String(original,StandardCharsets.UTF_8)));
                edit(a,"{\"value\":2}\n");press(a,"Review & apply");dialogButton("Reject");
                assertEquals(new String(original,StandardCharsets.UTF_8),saved(project,filename));
                press(a,"Review & apply");dialogButton("Apply");
                assertEquals("{\"value\":2}\n",saved(project,filename));
                press(a,"Undo last revision");dialogButton("Apply");
                assertEquals(new String(original,StandardCharsets.UTF_8),saved(project,filename));
            }
            try(InputStream in=CTX.getContentResolver().openInputStream(uri)){
                assertNotNull(in);assertArrayEquals("Imported original unchanged",original,NativeChatTransport.readBounded(in,65536));
            }
        } finally {
            if(uri!=null) CTX.getContentResolver().delete(uri,null,null);
            deleteOwnFixture(project);
        }
    }

    @Test public void editorKeyboardRotationAndDirtyBackPreserveDraft() {
        requireDisposable();
        String project=uniqueProject();
        try(ActivityScenario<MainActivity> main=ActivityScenario.launch(MainActivity.class);Visit visit=new Visit()) {
            LocalWorkspaceActivity a=visit.open(main);
            createProject(a,project);createFile(a,"draft.txt");
            edit(a,"synthetic unsaved draft");
            until("actual workspace window and editor visible",()->ui(a,x->{
                EditText e=editor(x);Rect rect=new Rect();
                return x.hasWindowFocus()&&e.isEnabled()&&e.isShown()&&e.getLocalVisibleRect(rect)&&!rect.isEmpty();
            }));
            Rect tapBounds=ui(a,x->{
                EditText e=editor(x);Rect rect=new Rect();int[] origin=new int[2];
                assertTrue(e.getLocalVisibleRect(rect));e.getLocationOnScreen(origin);
                rect.offset(origin[0],origin[1]);return rect;
            });
            assertTrue("Real tap to focus source editor",DEVICE.click(tapBounds.centerX(),tapBounds.centerY()));
            until("actual editor focus",()->ui(a,x->x.hasWindowFocus()&&editor(x).hasFocus()));
            until("real IME shown",()->ui(a,x->{
                WindowInsets in=editor(x).getRootWindowInsets();
                return in!=null&&in.isVisible(WindowInsets.Type.ime());
            }));
            try {
                until("visible source editor while real IME shown",()->ui(a,x->{
                    EditText e=editor(x);WindowInsets in=e.getRootWindowInsets();Rect rect=new Rect();
                    return in!=null&&in.isVisible(WindowInsets.Type.ime())&&e.hasFocus()&&e.getGlobalVisibleRect(rect)
                            &&rect.height()>=Math.round(48*x.getResources().getDisplayMetrics().density);
                }));
            } catch(AssertionError failure) {
                String metrics=ui(a,x->{
                    EditText e=editor(x);WindowInsets in=e.getRootWindowInsets();Rect rect=new Rect();
                    boolean visible=e.getGlobalVisibleRect(rect);
                    return "focused="+e.hasFocus()+", windowFocus="+x.hasWindowFocus()+", imeVisible="+
                            (in!=null&&in.isVisible(WindowInsets.Type.ime()))+", editorVisible="+visible+
                            ", visibleHeight="+rect.height()+", measuredHeight="+e.getHeight()+
                            ", paneHeight="+((View)e.getParent()).getHeight()+
                            ", contentHeight="+x.<View>findViewById(android.R.id.content).getHeight()+
                            ", screenHeightDp="+x.getResources().getConfiguration().screenHeightDp;
                });
                throw new AssertionError("IME resize geometry: "+metrics,failure);
            }
            ui(a,x->{x.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(editor(x).getWindowToken(),0);return null;});
            until("keyboard dismissed",()->ui(a,x->{
                WindowInsets in=editor(x).getRootWindowInsets();return in!=null&&!in.isVisible(WindowInsets.Type.ime());
            }));
            until("project actions restored",()->ui(a,x->findButton(x.getWindow().getDecorView(),"+ File")!=null));
            assertEquals("synthetic unsaved draft",draft(a));
            for(int orientation:new int[]{ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,ActivityInfo.SCREEN_ORIENTATION_PORTRAIT}){
                final int target=orientation==ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE?Configuration.ORIENTATION_LANDSCAPE:Configuration.ORIENTATION_PORTRAIT;
                ui(a,x->{x.setRequestedOrientation(orientation);return null;});
                until("rotated real Activity and usable editor",()->ui(a,x->{
                    Rect rect=new Rect();EditText e=editor(x);
                    return x.getResources().getConfiguration().orientation==target&&e.isShown()&&e.getGlobalVisibleRect(rect)
                        &&rect.height()>=Math.round(48*x.getResources().getDisplayMetrics().density);
                }));
                assertEquals("synthetic unsaved draft",draft(a));
            }
            DEVICE.pressBack();
            dialogButton("Keep editing");
            assertEquals("synthetic unsaved draft",draft(a));
            assertEquals("",saved(project,"draft.txt"));
        } finally {deleteOwnFixture(project);}
    }

    @Test public void staticCheckReceiptInvalidatesOnEditAndFileSwitch() throws Exception {
        requireDisposable();
        String project=uniqueProject(),valid="{\"value\":1}";
        String hash=String.format("%064x",new java.math.BigInteger(1,MessageDigest.getInstance("SHA-256").digest(valid.getBytes(StandardCharsets.UTF_8)))).substring(0,12);
        try(ActivityScenario<MainActivity> main=ActivityScenario.launch(MainActivity.class);Visit visit=new Visit()) {
            LocalWorkspaceActivity a=visit.open(main);
            createProject(a,project);createFile(a,"a.json");apply(a,valid);createFile(a,"b.txt");press(a,"a.json");
            press(a,"Run static checks");
            until("current exact check receipt",()->status(a).startsWith("Pass · Static check · a.json")&&status(a).contains("SHA-256 prefix "+hash));
            edit(a,"{\"value\":}");
            assertTrue(status(a).contains("Current draft is unchecked"));
            assertFalse(status(a).startsWith("Pass"));
            press(a,"Reset draft");dialogButton("Discard");
            assertEquals(valid,draft(a));
            press(a,"Run static checks");
            until("rechecked exact file",()->status(a).startsWith("Pass · Static check · a.json")&&status(a).contains("SHA-256 prefix "+hash));
            press(a,"b.txt");
            assertTrue(status(a).contains("Current draft is unchecked"));
            assertFalse(status(a).startsWith("Pass"));
            String log=new String(Files.readAllBytes(new File(projectHome(project),"history.txt").toPath()),StandardCharsets.UTF_8);
            String record="Pass · Checks · a.json · SHA-256 prefix "+hash;
            assertEquals("Both historical receipts remain",2,log.split(java.util.regex.Pattern.quote(record),-1).length-1);
        }finally{deleteOwnFixture(project);}
    }
}
