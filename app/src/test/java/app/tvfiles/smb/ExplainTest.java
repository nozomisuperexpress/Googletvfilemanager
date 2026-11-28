package app.tvfiles.smb;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import org.junit.Test;

public class ExplainTest {

    private static void says(String part, Throwable error, boolean guest) {
        String text = Explain.of(error, guest);
        assertTrue(text, text.contains(part));
    }

    @Test public void windowsRefusals() {
        says("not the PIN", new RuntimeException("STATUS_LOGON_FAILURE (0xc000006d): Authentication failed"),
                false);
        says("without an account", new RuntimeException("STATUS_LOGON_FAILURE (0xc000006d)"), true);
        says("Advanced Sharing", new IOException("outer",
                new RuntimeException("STATUS_ACCESS_DENIED (0xc0000022)")), false);
        says("no shared folder", new RuntimeException("STATUS_BAD_NETWORK_NAME (0xc00000cc)"), false);
        says("has a password", new RuntimeException("STATUS_ACCOUNT_RESTRICTION"), false);
    }

    @Test public void unreachableComputers() {
        says("didn't answer", new SocketTimeoutException("connect timed out"), false);
        says("isn't accepting", new ConnectException("Connection refused"), false);
        says("IP address", new UnknownHostException("nas"), false);
        says("Network share: something odd", new IOException("something odd"), false);
    }
}
