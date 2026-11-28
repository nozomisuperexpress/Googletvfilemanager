package app.tvfiles.smb;

import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.mssmb2.SMB2CreateDisposition;
import com.hierynomus.mssmb2.SMB2ImpersonationLevel;
import com.hierynomus.mssmb2.SMB2ShareAccess;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.connection.Connection;
import com.hierynomus.smbj.session.Session;
import com.hierynomus.smbj.share.NamedPipe;
import com.hierynomus.smbj.share.PipeShare;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;

/** Signs in to a computer and asks which folders it shares. */
public final class ShareList {
    private ShareList() {}

    /** The names of ordinary shared folders, alphabetically. Blocks. */
    public static List<String> of(String host, int port, String user, String password, String domain)
            throws IOException {
        try (SMBClient client = SmbFs.newClient();
                Connection connection = client.connect(host, port)) {
            Session session = connection.authenticate(SmbFs.auth(user, password, domain));
            try (PipeShare ipc = (PipeShare) session.connectShare("IPC$");
                    NamedPipe pipe = ipc.open("srvsvc", SMB2ImpersonationLevel.Impersonation,
                            EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE), null,
                            EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE),
                            SMB2CreateDisposition.FILE_OPEN, null)) {
                SrvSvc.Pipe io = new SrvSvc.Pipe() {
                    @Override public void write(byte[] message) {
                        pipe.write(message);
                    }
                    @Override public byte[] read() {
                        byte[] buffer = new byte[16 * 1024];
                        int n = pipe.read(buffer);
                        return Arrays.copyOf(buffer, Math.max(0, n));
                    }
                };
                List<String> out = new ArrayList<>();
                for (SrvSvc.Share s : SrvSvc.list(io, host)) {
                    if (s.browsable()) out.add(s.name);
                }
                out.sort(String.CASE_INSENSITIVE_ORDER);
                return out;
            }
        } catch (RuntimeException e) {
            throw SmbFs.wrap(e);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            // Closing the pipe or the connection can report its own errors.
            throw new IOException(e.getMessage(), e);
        }
    }
}
