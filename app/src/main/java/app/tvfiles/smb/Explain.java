package app.tvfiles.smb;

/** Turns a Windows file sharing error into what went wrong and what to change on the computer. */
public final class Explain {
    private Explain() {}

    private static final String PERMISSIONS = "On the PC, right-click the folder and choose Properties:\n"
            + "• Sharing tab › Advanced Sharing › Permissions: add your account (or Everyone) and "
            + "tick Read, and Change to allow copying to it.\n"
            + "• Security tab: allow the same account.";

    private static final String REACH = "Check that it is awake and on this network, that Windows has "
            + "the network set to Private, and that File and printer sharing is turned on.";

    /** The explanation of an error; guest is true when signing in without a user name. */
    public static String of(Throwable error, boolean guest) {
        StringBuilder all = new StringBuilder();
        Throwable t = error;
        for (int i = 0; t != null && i < 8; i++, t = t.getCause()) {
            all.append(t.getClass().getSimpleName()).append(": ").append(t.getMessage()).append('\n');
        }
        String text = all.toString();
        String lower = text.toLowerCase(java.util.Locale.ROOT);

        if (text.contains("STATUS_ACCOUNT_RESTRICTION") || text.contains("STATUS_LOGON_TYPE_NOT_GRANTED")) {
            return "Windows doesn't allow this account to sign in over the network. Accounts without "
                    + "a password are refused, so use one that has a password.";
        }
        if (text.contains("STATUS_PASSWORD_EXPIRED") || text.contains("STATUS_PASSWORD_MUST_CHANGE")) {
            return "That account's password has expired. Change it on the PC, then try again.";
        }
        if (text.contains("STATUS_ACCOUNT_DISABLED") || text.contains("STATUS_ACCOUNT_LOCKED_OUT")) {
            return "That account is disabled or locked on the PC.";
        }
        if (text.contains("STATUS_LOGON_FAILURE") || text.contains("STATUS_WRONG_PASSWORD")
                || text.contains("STATUS_NO_SUCH_USER")) {
            return guest ? needsAccount()
                    : "The user name or password wasn't accepted. Use the Windows account name and "
                    + "its password, not the PIN. For a Microsoft account that is usually the email "
                    + "address and the Microsoft password.";
        }
        if (text.contains("STATUS_BAD_NETWORK_NAME")) {
            return "That computer has no shared folder with this name.";
        }
        if (text.contains("STATUS_ACCESS_DENIED") || text.contains("STATUS_NETWORK_ACCESS_DENIED")) {
            return guest ? needsAccount()
                    : "You are signed in, but Windows doesn't allow this account to do that here.\n\n"
                    + PERMISSIONS;
        }
        if (text.contains("STATUS_SHARING_VIOLATION")) {
            return "The file is open in a program on that computer.";
        }
        if (text.contains("STATUS_DISK_FULL")) return "That computer's disk is full.";
        if (text.contains("STATUS_OBJECT_NAME_COLLISION")) return "Something with that name is already there.";
        if (text.contains("STATUS_OBJECT_NAME_NOT_FOUND") || text.contains("STATUS_OBJECT_PATH_NOT_FOUND")) {
            return "It is no longer there.";
        }
        if (guest && (lower.contains("guest") || lower.contains("signing"))) return needsAccount();
        if (text.contains("UnknownHostException")) {
            return "No computer with that name was found. Try its IP address.";
        }
        if (lower.contains("econnrefused") || lower.contains("connection refused")) {
            return "The computer answered but isn't accepting file sharing. " + REACH;
        }
        if (text.contains("SocketTimeoutException") || text.contains("NoRouteToHostException")
                || text.contains("ConnectException") || lower.contains("timed out")
                || lower.contains("timeout") || lower.contains("unreachable")) {
            return "The computer didn't answer. " + REACH;
        }
        if (lower.contains("dialect")) {
            return "That device only offers the old SMB1 kind of sharing, which isn't supported.";
        }
        String message = error.getMessage();
        return "Network share: " + (message == null ? error.getClass().getSimpleName() : message);
    }

    private static String needsAccount() {
        return "This computer doesn't allow signing in without an account. Enter the user name and "
                + "password of an account on it.";
    }
}
