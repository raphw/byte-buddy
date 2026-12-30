package net.bytebuddy.agent;

import net.bytebuddy.test.utility.JavaVersionRule;
import net.bytebuddy.test.utility.JnaRule;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.MethodRule;
import org.junit.rules.TestRule;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Array;
import java.net.SocketTimeoutException;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Validates that a privileged attachment does not touch files outside of the attachment folder if this folder's content is controlled
 * by another user. The tests simulate a root user by its id, the files are however always owned by the actual user.
 */
public class VirtualMachineForOpenJ9FolderTest {

    private static final String SECRET = "secret";

    private static final int PROCESS_ID = 42;

    @Rule
    public MethodRule javaVersionRule = new JavaVersionRule();

    @Rule
    public TestRule jnaRule = new JnaRule();

    private File temporaryFolder, attachFolder, outsideFolder, victim;

    private VirtualMachine.ForOpenJ9.Dispatcher dispatcher;

    @Before
    public void setUp() throws Exception {
        Assume.assumeTrue(File.separatorChar == '/');
        temporaryFolder = File.createTempFile("ibm", "folder").getCanonicalFile();
        assertThat(temporaryFolder.delete(), is(true));
        attachFolder = new File(temporaryFolder, ".com_ibm_tools_attach");
        outsideFolder = new File(temporaryFolder, "outside");
        assertThat(attachFolder.mkdirs(), is(true));
        assertThat(outsideFolder.mkdir(), is(true));
        victim = new File(outsideFolder, "victim");
        write(victim, SECRET);
        dispatcher = mock(VirtualMachine.ForOpenJ9.Dispatcher.class);
        when(dispatcher.getTemporaryFolder(Integer.toString(PROCESS_ID))).thenReturn(temporaryFolder.getPath());
        when(dispatcher.isExistingProcess(PROCESS_ID)).thenReturn(true);
    }

    @After
    public void tearDown() throws Exception {
        if (temporaryFolder != null) {
            delete(temporaryFolder);
        }
    }

    @Test(timeout = 20000L)
    @JavaVersionRule.Enforce(7)
    public void testRegularFolder() throws Exception {
        virtualMachine("vm", PROCESS_ID, "vm", new File(attachFolder, "vm/attachNotificationSync").getPath());
        write(new File(attachFolder, "vm/replyInfo"), "stale");
        assertTimeout();
        assertThat(new File(attachFolder, "vm/attachNotificationSync").isFile(), is(true));
        assertThat(new File(attachFolder, "vm/replyInfo").exists(), is(false));
        assumePinnedFolder(); // Otherwise, permissions are set by the mocked dispatcher.
        assertThat(permissions(new File(attachFolder, "_attachlock")), is("rw-rw-rw-"));
        assertThat(permissions(new File(attachFolder, "_master")), is("rw-rw-rw-"));
    }

    @Test(timeout = 20000L)
    @JavaVersionRule.Enforce(7)
    public void testLockFileSymbolicLink() throws Exception {
        for (String name : new String[]{"_attachlock", "_master"}) {
            String permissions = permissions(victim);
            File link = new File(attachFolder, name);
            link(link, victim);
            assertRejected();
            assertThat(permissions(victim), is(permissions));
            assertThat(link.delete(), is(true));
        }
    }

    @Test(timeout = 20000L)
    @JavaVersionRule.Enforce(7)
    public void testAttachFolderSymbolicLink() throws Exception {
        assertThat(attachFolder.delete(), is(true));
        link(attachFolder, outsideFolder);
        assertRejected();
        assertOutsideUntouched();
    }

    @Test(timeout = 20000L)
    @JavaVersionRule.Enforce(7)
    public void testReplySymbolicLink() throws Exception {
        virtualMachine("vm", PROCESS_ID, "vm", null);
        link(new File(attachFolder, "vm/replyInfo"), victim);
        assertTimeout();
        assertOutsideUntouched();
    }

    @Test(timeout = 20000L)
    @JavaVersionRule.Enforce(7)
    public void testVirtualMachineIdTraversal() throws Exception {
        virtualMachine("vm", PROCESS_ID, "../outside", null);
        assertRejected();
        assertOutsideUntouched();
    }

    @Test(timeout = 20000L)
    @JavaVersionRule.Enforce(7)
    public void testVirtualMachineIdSymbolicLink() throws Exception {
        virtualMachine("vm", PROCESS_ID, "link", null);
        link(new File(attachFolder, "link"), outsideFolder);
        assertRejected();
        assertOutsideUntouched();
    }

    @Test(timeout = 20000L)
    @JavaVersionRule.Enforce(7)
    public void testNotificationSyncOutsideOfFolder() throws Exception {
        virtualMachine("vm", PROCESS_ID, "vm", null);
        virtualMachine("path", 0, "path", new File(outsideFolder, "created").getPath());
        virtualMachine("link", 0, "link", new File(attachFolder, "link/attachNotificationSync").getPath());
        link(new File(attachFolder, "link/attachNotificationSync"), new File(outsideFolder, "created"));
        assertTimeout();
        assertOutsideUntouched();
    }

    @Test(timeout = 20000L)
    @JavaVersionRule.Enforce(7)
    public void testMalformedDescriptorIsIgnored() throws Exception {
        virtualMachine("vm", PROCESS_ID, "vm", null);
        assertThat(new File(attachFolder, "malformed").mkdir(), is(true));
        write(new File(attachFolder, "malformed/attachInfo"), "processId=\\u000g");
        assertThat(new File(attachFolder, "empty").mkdir(), is(true));
        write(new File(attachFolder, "empty/attachInfo"), "");
        assertTimeout();
    }

    @Test(timeout = 20000L)
    @JavaVersionRule.Enforce(7)
    public void testStaleFolderIsRemoved() throws Exception {
        virtualMachine("vm", PROCESS_ID, "vm", null);
        virtualMachine("stale", PROCESS_ID + 1, "stale", null);
        virtualMachine("other", PROCESS_ID + 1, "other", null);
        write(new File(attachFolder, "other/unrelated"), SECRET);
        assertTimeout();
        assertThat(new File(attachFolder, "stale").exists(), is(false));
        assertThat(new File(attachFolder, "other/unrelated").isFile(), is(true));
    }

    @Test
    public void testExistingProcess() throws Exception {
        VirtualMachine.ForOpenJ9.Dispatcher dispatcher = new VirtualMachine.ForOpenJ9.Dispatcher.ForJnaPosixEnvironment(15,
                100,
                TimeUnit.MILLISECONDS);
        assertThat(dispatcher.isExistingProcess(dispatcher.pid()), is(true));
        assertThat(dispatcher.isExistingProcess(1), is(true)); // Typically not permitted to be signaled.
        assertThat(dispatcher.isExistingProcess(Integer.MAX_VALUE), is(false));
    }

    @Test(timeout = 20000L)
    @JavaVersionRule.Enforce(7)
    public void testLockFileExchangedDuringAttachment() throws Exception {
        assumePinnedFolder();
        String permissions = permissions(victim);
        final File file = new File(attachFolder, "_attachlock"), other = new File(attachFolder, "_other");
        Exchange exchange = new Exchange() {
            @Override
            protected void exchange() throws Exception {
                link(other, victim);
                if (!other.renameTo(file) || !other.createNewFile() || !other.renameTo(file)) {
                    throw new IOException();
                }
            }
        };
        exchange.start();
        try {
            long end = System.currentTimeMillis() + 2000L;
            while (System.currentTimeMillis() < end) {
                try {
                    VirtualMachine.ForOpenJ9.attach(Integer.toString(PROCESS_ID), 1, dispatcher);
                    fail();
                } catch (IOException ignored) {
                    /* expected */
                } catch (IllegalStateException ignored) {
                    /* expected */
                }
                assertThat(permissions(victim), is(permissions));
            }
        } finally {
            exchange.terminate();
        }
    }

    @Test(timeout = 20000L)
    @JavaVersionRule.Enforce(7)
    public void testReplyExchangedDuringAttachment() throws Exception {
        assumePinnedFolder();
        virtualMachine("vm", PROCESS_ID, "vm", null);
        final File reply = new File(attachFolder, "vm/replyInfo");
        Exchange exchange = new Exchange() {
            @Override
            protected void exchange() throws Exception {
                if (reply.delete()) {
                    link(reply, victim);
                }
            }
        };
        exchange.start();
        try {
            long end = System.currentTimeMillis() + 2000L;
            while (System.currentTimeMillis() < end) {
                try {
                    VirtualMachine.ForOpenJ9.attach(Integer.toString(PROCESS_ID), 1, dispatcher);
                    fail();
                } catch (IOException ignored) {
                    /* expected */
                } catch (IllegalStateException ignored) {
                    /* expected */
                }
                assertOutsideUntouched();
            }
        } finally {
            exchange.terminate();
        }
    }

    private void assertTimeout() throws Exception {
        try {
            VirtualMachine.ForOpenJ9.attach(Integer.toString(PROCESS_ID), 100, dispatcher);
            fail();
        } catch (SocketTimeoutException ignored) {
            /* expected */
        }
    }

    private void assertRejected() throws Exception {
        try {
            VirtualMachine.ForOpenJ9.attach(Integer.toString(PROCESS_ID), 100, dispatcher);
            fail();
        } catch (SocketTimeoutException exception) {
            throw new AssertionError("Attachment was not rejected");
        } catch (IOException ignored) {
            /* expected */
        }
    }

    private void assertOutsideUntouched() throws Exception {
        assertThat(outsideFolder.list().length, is(1));
        BufferedReader reader = new BufferedReader(new FileReader(victim));
        try {
            assertThat(reader.readLine(), is(SECRET));
        } finally {
            reader.close();
        }
    }

    private void assumePinnedFolder() throws Exception {
        VirtualMachine.ForOpenJ9.Folder folder = VirtualMachine.ForOpenJ9.Folder.of(attachFolder, dispatcher);
        try {
            Assume.assumeTrue(folder instanceof VirtualMachine.ForOpenJ9.Folder.ForSecureDirectoryStream);
        } finally {
            folder.close();
        }
    }

    private void virtualMachine(String name, int processId, String vmId, String attachNotificationSync) throws Exception {
        File folder = new File(attachFolder, name);
        assertThat(folder.mkdir(), is(true));
        Properties properties = new Properties();
        properties.setProperty("processId", Integer.toString(processId));
        properties.setProperty("userUid", "12345");
        properties.setProperty("vmId", vmId);
        if (attachNotificationSync != null) {
            properties.setProperty("attachNotificationSync", attachNotificationSync);
        }
        OutputStream outputStream = new FileOutputStream(new File(folder, "attachInfo"));
        try {
            properties.store(outputStream, null);
        } finally {
            outputStream.close();
        }
    }

    private static void write(File file, String content) throws Exception {
        OutputStream outputStream = new FileOutputStream(file);
        try {
            outputStream.write(content.getBytes("UTF-8"));
        } finally {
            outputStream.close();
        }
    }

    private static Object path(File file) throws Exception {
        return File.class.getMethod("toPath").invoke(file);
    }

    private static void link(File link, File target) throws Exception {
        Object attributes = Array.newInstance(Class.forName("java.nio.file.attribute.FileAttribute"), 0);
        Class.forName("java.nio.file.Files")
                .getMethod("createSymbolicLink", Class.forName("java.nio.file.Path"), Class.forName("java.nio.file.Path"), attributes.getClass())
                .invoke(null, path(link), path(target), attributes);
    }

    private static String permissions(File file) throws Exception {
        Object options = Array.newInstance(Class.forName("java.nio.file.LinkOption"), 0);
        Object permissions = Class.forName("java.nio.file.Files")
                .getMethod("getPosixFilePermissions", Class.forName("java.nio.file.Path"), options.getClass())
                .invoke(null, path(file), options);
        return (String) Class.forName("java.nio.file.attribute.PosixFilePermissions")
                .getMethod("toString", java.util.Set.class)
                .invoke(null, permissions);
    }

    private static void delete(File file) {
        if (!file.delete()) { // Deletes symbolic links without following them.
            File[] child = file.listFiles();
            if (child != null) {
                for (File aChild : child) {
                    delete(aChild);
                }
            }
            file.delete();
        }
    }

    private abstract static class Exchange extends Thread {

        private final AtomicBoolean active = new AtomicBoolean(true);

        protected abstract void exchange() throws Exception;

        @Override
        public void run() {
            while (active.get()) {
                try {
                    exchange();
                } catch (Exception ignored) {
                    /* do nothing */
                }
            }
        }

        protected void terminate() throws InterruptedException {
            active.set(false);
            join();
        }
    }
}
