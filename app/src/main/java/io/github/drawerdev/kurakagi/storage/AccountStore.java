package io.github.drawerdev.kurakagi.storage;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Decides how the saved accounts are read and written, so that damaged data is never
 * overwritten and readable accounts are rescued one by one. Pure Java: the Android side
 * (SharedPreferences, files) sits behind {@link Backend}.
 * Android 2.1 (API 7) compatible.
 *
 * Three things are kept: the primary (accounts_json in the preferences file, the same as in
 * 1.1.1), a copy with the same content (accounts_copy.json), and damaged content that could
 * not be read (accounts_damaged_&lt;time&gt;.bin). A save is refused while unreadable content
 * has not been kept.
 */
public final class AccountStore {

    public enum Notice { NONE, RESTORED, PARTIAL, UNREADABLE }

    public enum DeleteResult { DELETED, NOT_FOUND, SAVE_FAILED }

    public interface Backend {
        /** The value of accounts_json. null if the key does not exist. */
        String readPrimary();

        /** commit() result. null removes the key. */
        boolean writePrimary(String json);

        /** Call after readPrimary(). */
        boolean primaryFileExists();

        /** The whole XML file. */
        byte[] readPrimaryFile() throws IOException;

        /** null if there is no copy. */
        byte[] readCopy() throws IOException;

        void writeCopy(byte[] data) throws IOException;

        /** Does nothing if the same content is already kept. */
        void keepDamaged(byte[] data) throws IOException;
    }

    /** The copy and damaged files. The four primary methods are left to the subclass. */
    public abstract static class FileBackend implements Backend {
        public static final String COPY_NAME = "accounts_copy.json";
        private static final String DAMAGED_PREFIX = "accounts_damaged_";
        private static final String DAMAGED_SUFFIX = ".bin";

        protected final File dir;

        protected FileBackend(File dir) {
            this.dir = dir;
        }

        public byte[] readCopy() throws IOException {
            File f = new File(requireDir(), COPY_NAME);
            if (!f.exists()) return null;
            return readFile(f);
        }

        public void writeCopy(byte[] data) throws IOException {
            writeAtomically(new File(requireDir(), COPY_NAME), data);
        }

        public void keepDamaged(byte[] data) throws IOException {
            File d = requireDir();
            File[] files = d.listFiles();
            if (files != null) {
                for (int i = 0; i < files.length; i++) {
                    String name = files[i].getName();
                    if (!name.startsWith(DAMAGED_PREFIX) || !name.endsWith(DAMAGED_SUFFIX)) continue;
                    if (files[i].length() != data.length) continue;
                    try {
                        if (Arrays.equals(readFile(files[i]), data)) return;
                    } catch (IOException e) {
                        // cannot read it: treat it as a different one
                    }
                }
            }
            long t = System.currentTimeMillis();
            File target = new File(d, DAMAGED_PREFIX + t + DAMAGED_SUFFIX);
            while (target.exists()) {
                t++;
                target = new File(d, DAMAGED_PREFIX + t + DAMAGED_SUFFIX);
            }
            writeAtomically(target, data);
        }

        /** Reads a whole file. */
        public static byte[] readFile(File f) throws IOException {
            InputStream in = new FileInputStream(f);
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            } finally {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }

        private File requireDir() throws IOException {
            if (dir == null) throw new IOException("No directory");
            if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
                throw new IOException("Cannot create " + dir);
            }
            return dir;
        }

        /** temp file, flush, sync, close, then rename. The temp name never ends with .bin. */
        private static void writeAtomically(File target, byte[] data) throws IOException {
            File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
            boolean done = false;
            try {
                FileOutputStream out = new FileOutputStream(tmp);
                try {
                    out.write(data);
                    out.flush();
                    out.getFD().sync();
                } finally {
                    out.close();
                }
                if (!tmp.renameTo(target)) {
                    // On Android renameTo replaces the target. This fallback is for the JVM on
                    // Windows (unit tests), where renameTo refuses to overwrite.
                    target.delete();
                    if (!tmp.renameTo(target)) {
                        throw new IOException("Cannot replace " + target);
                    }
                }
                done = true;
            } finally {
                if (!done) {
                    tmp.delete();
                }
            }
        }
    }

    public static final class Snapshot {
        public final List<Account> accounts;
        public final Notice notice;
        public final boolean damagedKept;
        public final boolean canSave;

        public Snapshot(List<Account> accounts, Notice notice, boolean damagedKept, boolean canSave) {
            this.accounts = accounts;
            this.notice = notice;
            this.damagedKept = damagedKept;
            this.canSave = canSave;
        }
    }

    private final Backend backend;
    private Snapshot last;

    public AccountStore(Backend backend) {
        this.backend = backend;
    }

    private static final int NORMAL = 0;
    private static final int PARTIAL = 1;
    private static final int UNREADABLE = 2;
    private static final int NONE = 3; // copy only: there is no copy
    private static final int ABSENT = 4; // primary only: nothing was ever saved

    private static final class Parsed {
        final int state;
        final List<Account> accounts;

        Parsed(int state, List<Account> accounts) {
            this.state = state;
            this.accounts = accounts;
        }
    }

    /** Reads a JSON array one account at a time. */
    private static Parsed parse(String text) {
        List<Account> accounts = new ArrayList<Account>();
        if (text == null || text.length() == 0) {
            return new Parsed(UNREADABLE, accounts);
        }
        JSONArray array;
        try {
            array = new JSONArray(text);
        } catch (JSONException e) {
            return new Parsed(UNREADABLE, accounts);
        } catch (RuntimeException e) {
            // older Android versions throw e.g. NumberFormatException for a bad unicode escape
            return new Parsed(UNREADABLE, accounts);
        }
        boolean bad = false;
        int len = array.length();
        for (int i = 0; i < len; i++) {
            Account account = null;
            try {
                JSONObject obj = array.optJSONObject(i);
                if (obj != null && !obj.isNull("secret")) {
                    account = Account.fromJson(obj);
                }
            } catch (JSONException e) {
                account = null;
            } catch (RuntimeException e) {
                account = null;
            }
            if (account == null) {
                bad = true;
            } else {
                accounts.add(account);
            }
        }
        return new Parsed(bad ? PARTIAL : NORMAL, accounts);
    }

    private static byte[] utf8(String s) {
        try {
            return s.getBytes("UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 not supported", e);
        }
    }

    private static String utf8String(byte[] b) {
        try {
            return new String(b, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 not supported", e);
        }
    }

    /**
     * True if the file is only an optional XML declaration and an empty map. After a first save
     * fails (no space left), Android puts the old value back with a commit that can still
     * succeed, and the file is left as an empty map. That is "nothing saved yet", not damage.
     */
    private static boolean isEmptyMap(byte[] file) {
        String s = utf8String(file).trim();
        if (s.startsWith("<?xml")) {
            int end = s.indexOf("?>");
            if (end < 0) return false;
            s = s.substring(end + 2).trim();
        }
        return s.matches("<map\\s*/>") || s.matches("<map\\s*>\\s*</map\\s*>");
    }

    private boolean keep(byte[] data) {
        if (data == null) return false;
        try {
            backend.keepDamaged(data);
            return true;
        } catch (IOException e) {
            return false;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean hasId(List<Account> list, String id) {
        for (int i = 0; i < list.size(); i++) {
            String other = list.get(i).getId();
            if (id == null ? other == null : id.equals(other)) return true;
        }
        return false;
    }

    private static List<Account> mergeMissing(List<Account> base, List<Account> extra) {
        List<Account> out = new ArrayList<Account>(base);
        for (int i = 0; i < extra.size(); i++) {
            if (!hasId(base, extra.get(i).getId())) out.add(extra.get(i));
        }
        return out;
    }

    public Snapshot load() {
        Snapshot s = doLoad();
        last = s;
        return s;
    }

    /** The result of the latest load() (also the ones inside save, add and delete). */
    public Snapshot lastSnapshot() {
        return last;
    }

    private Snapshot doLoad() {
        String json = backend.readPrimary();
        Parsed primary;
        if (json != null) {
            primary = parse(json);
        } else if (!backend.primaryFileExists()) {
            primary = new Parsed(ABSENT, new ArrayList<Account>());
        } else {
            byte[] file = null;
            try {
                file = backend.readPrimaryFile();
            } catch (IOException e) {
                file = null;
            }
            if (file != null && isEmptyMap(file)) {
                primary = new Parsed(ABSENT, new ArrayList<Account>());
            } else {
                primary = new Parsed(UNREADABLE, new ArrayList<Account>());
            }
        }

        byte[] copyBytes = null;
        boolean copyIoError = false;
        try {
            copyBytes = backend.readCopy();
        } catch (IOException e) {
            copyIoError = true;
        } catch (RuntimeException e) {
            copyIoError = true;
        }
        Parsed copy;
        if (copyIoError) {
            copy = new Parsed(UNREADABLE, new ArrayList<Account>());
        } else if (copyBytes == null) {
            copy = new Parsed(NONE, new ArrayList<Account>());
        } else {
            copy = parse(utf8String(copyBytes));
        }

        if (primary.state == NORMAL) {
            if (copyBytes == null || !Arrays.equals(utf8(json), copyBytes)) {
                try {
                    backend.writeCopy(utf8(json));
                } catch (IOException ignored) {
                } catch (RuntimeException ignored) {
                }
            }
            return new Snapshot(primary.accounts, Notice.NONE, false, true);
        }

        if (primary.state == ABSENT && (copy.state == NONE
                || (copy.state == NORMAL && copy.accounts.size() == 0))) {
            return new Snapshot(new ArrayList<Account>(), Notice.NONE, false, true);
        }

        // Something is damaged: keep it first.
        boolean allKept = true;
        int toKeep = 0;
        if (primary.state == PARTIAL || primary.state == UNREADABLE) {
            toKeep++;
            byte[] data = null;
            if (backend.primaryFileExists()) {
                try {
                    data = backend.readPrimaryFile();
                } catch (IOException e) {
                    data = null;
                }
            }
            if (data == null && json != null) {
                data = utf8(json);
            }
            if (!keep(data)) allKept = false;
        }
        if (copy.state == PARTIAL || copy.state == UNREADABLE) {
            toKeep++;
            if (!keep(copyBytes)) allKept = false;
        }
        boolean damagedKept = toKeep > 0 && allKept;

        if (copy.state == NORMAL) {
            List<Account> list = mergeMissing(copy.accounts, primary.accounts);
            if (allKept) {
                writeList(list);
            }
            return new Snapshot(list, Notice.RESTORED, damagedKept, allKept);
        }

        List<Account> list = mergeMissing(primary.accounts, copy.accounts);
        Notice notice = list.size() == 0 ? Notice.UNREADABLE : Notice.PARTIAL;
        return new Snapshot(list, notice, damagedKept, allKept);
    }

    /** primary first (put the old value back in memory if it fails), then the copy. */
    private boolean writeList(List<Account> accounts) {
        String json;
        try {
            json = TokenStorage.exportToJson(accounts);
        } catch (JSONException e) {
            return false;
        } catch (RuntimeException e) {
            return false;
        }
        String previous = backend.readPrimary();
        if (!backend.writePrimary(json)) {
            backend.writePrimary(previous);
            return false;
        }
        try {
            backend.writeCopy(utf8(json));
        } catch (IOException ignored) {
            // the next load() writes it again
        } catch (RuntimeException ignored) {
        }
        return true;
    }

    public boolean save(List<Account> accounts) {
        if (accounts == null) return false;
        if (!load().canSave) return false;
        return writeList(accounts);
    }

    public boolean add(Account account) {
        if (account == null) return false;
        Snapshot s = load();
        if (!s.canSave) return false;
        List<Account> list = new ArrayList<Account>(s.accounts);
        list.add(account);
        return writeList(list);
    }

    public DeleteResult delete(String id) {
        if (id == null || id.length() == 0) return DeleteResult.NOT_FOUND;
        Snapshot s = load();
        List<Account> list = new ArrayList<Account>(s.accounts);
        boolean removed = false;
        for (int i = 0; i < list.size(); i++) {
            if (id.equals(list.get(i).getId())) {
                list.remove(i);
                removed = true;
                break;
            }
        }
        if (!removed) return DeleteResult.NOT_FOUND;
        if (!s.canSave) return DeleteResult.SAVE_FAILED;
        return writeList(list) ? DeleteResult.DELETED : DeleteResult.SAVE_FAILED;
    }
}
