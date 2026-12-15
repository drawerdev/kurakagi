package io.github.drawerdev.kurakagi;

import io.github.drawerdev.kurakagi.storage.Account;
import io.github.drawerdev.kurakagi.storage.AccountStore;
import io.github.drawerdev.kurakagi.storage.AccountStore.DeleteResult;
import io.github.drawerdev.kurakagi.storage.AccountStore.Notice;
import io.github.drawerdev.kurakagi.storage.AccountStore.Snapshot;
import io.github.drawerdev.kurakagi.storage.TokenStorage;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Saved accounts must survive damaged data. AccountStore is tested against a fake that
 * behaves like Android's SharedPreferences (a failed commit() still changes the value in memory,
 * a broken XML file reads as "no key"), plus real files for the copy and damaged-file parts.
 * Sample secret: JBSWY3DPEHPK3PXP only.
 */
public class AccountStoreTest {

    private static final String SECRET = "JBSWY3DPEHPK3PXP";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String XML_HEAD = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    // ------------------------------------------------------------------ fake

    /** Looks like SharedPreferences plus the copy and damaged files. */
    static final class FakeBackend implements AccountStore.Backend {
        /** Content of shared_prefs/kurakagi_tokens_pref.xml on disk. null = no file. */
        String diskXml;
        /** The value of accounts_json in memory. null = no key. */
        String memKey;
        byte[] copy;
        final List<byte[]> damaged = new ArrayList<byte[]>();

        boolean failPrimary;
        int failPrimaryNext;
        boolean failCopy;
        int failCopyNext;
        boolean failKeep;
        int failKeepNext;

        int primaryWrites;
        int copyWrites;
        int keepCalls;

        static String xml(String value) {
            if (value == null) {
                return XML_HEAD + "<map />\n";
            }
            return XML_HEAD + "<map>\n    <string name=\"accounts_json\">" + escape(value)
                    + "</string>\n</map>\n";
        }

        static String escape(String s) {
            return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                    .replace("\"", "&quot;").replace("'", "&apos;");
        }

        static String unescape(String s) {
            return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                    .replace("&apos;", "'").replace("&amp;", "&");
        }

        /** Disk gets a normal file holding this value, memory is loaded from it. */
        void setDisk(String json) {
            diskXml = xml(json);
            reopen();
        }

        void setDiskRaw(String rawXml) {
            diskXml = rawXml;
            reopen();
        }

        /** A value only in memory (the first save failed, nothing on disk). */
        void setMemoryOnly(String json) {
            diskXml = null;
            memKey = json;
        }

        void setCopy(String json) {
            copy = json.getBytes(UTF8);
        }

        /** Reload memory from disk, as a new process does. A broken XML gives no key. */
        void reopen() {
            memKey = null;
            if (diskXml == null) return;
            String x = diskXml;
            String open = "<string name=\"accounts_json\">";
            int s = x.indexOf(open);
            if (s < 0) return;
            int e = x.indexOf("</string>", s);
            if (e < 0) return;
            if (!x.trim().endsWith("</map>")) return;
            memKey = unescape(x.substring(s + open.length(), e));
        }

        public String readPrimary() {
            return memKey;
        }

        public boolean writePrimary(String json) {
            primaryWrites++;
            memKey = json; // memory changes even when the commit fails
            boolean fail = false;
            if (failPrimaryNext > 0) {
                failPrimaryNext--;
                fail = true;
            } else if (failPrimary) {
                fail = true;
            }
            if (fail) return false;
            diskXml = xml(json);
            return true;
        }

        public boolean primaryFileExists() {
            return diskXml != null;
        }

        public byte[] readPrimaryFile() throws IOException {
            if (diskXml == null) throw new IOException("no file");
            return diskXml.getBytes(UTF8);
        }

        public byte[] readCopy() throws IOException {
            return copy == null ? null : copy.clone();
        }

        public void writeCopy(byte[] data) throws IOException {
            copyWrites++;
            boolean fail = false;
            if (failCopyNext > 0) {
                failCopyNext--;
                fail = true;
            } else if (failCopy) {
                fail = true;
            }
            if (fail) throw new IOException("copy write failed");
            copy = data.clone();
        }

        public void keepDamaged(byte[] data) throws IOException {
            keepCalls++;
            boolean fail = false;
            if (failKeepNext > 0) {
                failKeepNext--;
                fail = true;
            } else if (failKeep) {
                fail = true;
            }
            if (fail) throw new IOException("keep failed");
            if (hasDamaged(data)) return;
            damaged.add(data.clone());
        }

        boolean hasDamaged(byte[] data) {
            for (int i = 0; i < damaged.size(); i++) {
                if (Arrays.equals(damaged.get(i), data)) return true;
            }
            return false;
        }
    }

    // --------------------------------------------------------------- helpers

    private FakeBackend fake = new FakeBackend();
    private AccountStore store = new AccountStore(fake);

    private static Account acct(String id) {
        return new Account(id, "label-" + id, "Example", SECRET, 6, 30, "HmacSHA1", 1700000000000L);
    }

    private static String arrayOf(Account... accounts) throws Exception {
        return TokenStorage.exportToJson(Arrays.asList(accounts));
    }

    private static String elem(Account a) throws Exception {
        return a.toJson().toString();
    }

    private static String rawArray(String... elements) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < elements.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(elements[i]);
        }
        return sb.append(']').toString();
    }

    private static byte[] bytes(String s) {
        return s.getBytes(UTF8);
    }

    private static String truncated(String xml) {
        return xml.substring(0, xml.length() - 20);
    }

    private static List<String> ids(Snapshot s) {
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < s.accounts.size(); i++) out.add(s.accounts.get(i).getId());
        return out;
    }

    private static void assertIds(Snapshot s, String... expected) {
        assertEquals(Arrays.asList(expected), ids(s));
    }

    private static void assertIdSet(Snapshot s, String... expected) {
        assertEquals(expected.length, s.accounts.size());
        assertEquals(new HashSet<String>(Arrays.asList(expected)), new HashSet<String>(ids(s)));
    }

    private void assertNoWrites() {
        assertEquals("primary writes", 0, fake.primaryWrites);
        assertEquals("copy writes", 0, fake.copyWrites);
    }

    /** The primary file with 2 accounts, then broken in shape "truncated XML". */
    private byte[] breakByTruncation(Account... accounts) throws Exception {
        fake.setDisk(arrayOf(accounts));
        fake.setDiskRaw(truncated(fake.diskXml));
        return bytes(fake.diskXml);
    }

    /** accounts_json = [valid, 42, valid]. Returns the XML bytes. */
    private byte[] partialPrimary(Account first, Account second) throws Exception {
        fake.setDisk(rawArray(elem(first), "42", elem(second)));
        return bytes(fake.diskXml);
    }

    // ============================================== 1. A-D (the reproduced cases)

    @Test
    public void a_truncatedXml_noCopy_isUnreadable_addKeepsTheDamagedFile() throws Exception {
        byte[] original = breakByTruncation(acct("a1"), acct("a2"));
        Snapshot s = store.load();
        assertEquals(0, s.accounts.size());
        assertEquals(Notice.UNREADABLE, s.notice);
        assertTrue(s.damagedKept);
        assertTrue(s.canSave);
        assertTrue(store.add(acct("new")));
        assertIds(store.load(), "new");
        assertTrue("the original content is kept", fake.hasDamaged(original));
    }

    @Test
    public void a_truncatedXml_withCopy_restoresAndAddMakesThree() throws Exception {
        breakByTruncation(acct("a1"), acct("a2"));
        fake.setCopy(arrayOf(acct("a1"), acct("a2")));
        Snapshot s = store.load();
        assertEquals(Notice.RESTORED, s.notice);
        assertIds(s, "a1", "a2");
        assertTrue(store.add(acct("new")));
        Snapshot after = store.load();
        assertEquals(Notice.NONE, after.notice);
        assertIdSet(after, "a1", "a2", "new");
    }

    @Test
    public void b_oneBadElement_noCopy_keepsTheTwoGoodOnes() throws Exception {
        byte[] original = partialPrimary(acct("b1"), acct("b2"));
        Snapshot s = store.load();
        assertEquals(Notice.PARTIAL, s.notice);
        assertIds(s, "b1", "b2");
        assertTrue(s.damagedKept);
        assertTrue(fake.hasDamaged(original));
    }

    @Test
    public void b_oneBadElement_addMakesThree() throws Exception {
        partialPrimary(acct("b1"), acct("b2"));
        assertTrue(store.add(acct("new")));
        fake.reopen();
        Snapshot after = store.load();
        assertEquals(Notice.NONE, after.notice);
        assertIdSet(after, "b1", "b2", "new");
    }

    @Test
    public void c_emptyFile_noCopy_isUnreadable_andSavingStillWorks() throws Exception {
        fake.setDiskRaw("");
        Snapshot s = store.load();
        assertEquals(0, s.accounts.size());
        assertEquals(Notice.UNREADABLE, s.notice);
        assertTrue(s.canSave);
        assertTrue(s.damagedKept);
        assertEquals(1, fake.damaged.size());
        assertEquals(0, fake.damaged.get(0).length);
        assertTrue(store.add(acct("new")));
        assertIds(store.load(), "new");
    }

    @Test
    public void c_emptyFile_withCopy_restoresAndAddMakesThree() throws Exception {
        fake.setDiskRaw("");
        fake.setCopy(arrayOf(acct("c1"), acct("c2")));
        Snapshot s = store.load();
        assertEquals(Notice.RESTORED, s.notice);
        assertIds(s, "c1", "c2");
        assertTrue(s.canSave);
        assertTrue(s.damagedKept);
        assertEquals(1, fake.damaged.size());
        assertTrue(store.add(acct("new")));
        assertIdSet(store.load(), "c1", "c2", "new");
    }

    @Test
    public void d_saveFailure_returnsFalse_reopenedListIsUnchanged() throws Exception {
        fake.setDisk(arrayOf(acct("d1"), acct("d2")));
        fake.setCopy(arrayOf(acct("d1"), acct("d2")));
        fake.failPrimary = true;
        assertFalse(store.add(acct("lost")));
        fake.reopen();
        assertIds(store.load(), "d1", "d2");
    }

    // ===================================== 2. The table of "when reading" (row = test)

    // Row 1: primary normal, copy anything
    @Test
    public void row1_normal_noCopy_writesTheCopy() throws Exception {
        String json = arrayOf(acct("n1"), acct("n2"));
        fake.setDisk(json);
        Snapshot s = store.load();
        assertEquals(Notice.NONE, s.notice);
        assertTrue(s.canSave);
        assertIds(s, "n1", "n2");
        assertArrayEquals(bytes(json), fake.copy);
        assertEquals("the primary is not rewritten", 0, fake.primaryWrites);
    }

    @Test
    public void row1_normal_copyDiffers_rewritesTheCopy() throws Exception {
        String json = arrayOf(acct("n1"), acct("n2"));
        fake.setDisk(json);
        fake.setCopy(arrayOf(acct("n1")));
        assertEquals(Notice.NONE, store.load().notice);
        assertArrayEquals(bytes(json), fake.copy);
    }

    @Test
    public void row1_normal_copyUnreadable_rewritesTheCopy() throws Exception {
        String json = arrayOf(acct("n1"));
        fake.setDisk(json);
        fake.setCopy("not json at all");
        assertEquals(Notice.NONE, store.load().notice);
        assertArrayEquals(bytes(json), fake.copy);
    }

    @Test
    public void row1_normal_copyPartial_rewritesTheCopy() throws Exception {
        String json = arrayOf(acct("n1"));
        fake.setDisk(json);
        fake.setCopy(rawArray(elem(acct("n9")), "42"));
        assertEquals(Notice.NONE, store.load().notice);
        assertArrayEquals(bytes(json), fake.copy);
    }

    @Test
    public void row1_normal_copyWriteFailure_doesNotStop() throws Exception {
        fake.setDisk(arrayOf(acct("n1"), acct("n2")));
        fake.failCopy = true;
        Snapshot s = store.load();
        assertEquals(Notice.NONE, s.notice);
        assertIds(s, "n1", "n2");
        assertTrue(s.canSave);
        assertTrue("the copy write was tried", fake.copyWrites >= 1);
        assertTrue(store.add(acct("n3")));
    }

    @Test
    public void row1_normal_zeroAccountsWithKey_isNormal() throws Exception {
        fake.setDisk("[]");
        Snapshot s = store.load();
        assertEquals(Notice.NONE, s.notice);
        assertEquals(0, s.accounts.size());
        assertTrue(s.canSave);
    }

    @Test
    public void row1_normal_noCopyWriteOnEveryOtherLoad_secondLoadWritesNothing() throws Exception {
        fake.setDisk(arrayOf(acct("n1"), acct("n2")));
        store.load();
        int primary = fake.primaryWrites;
        int copyWrites = fake.copyWrites;
        int keep = fake.keepCalls;
        store.load();
        store.load();
        assertEquals(primary, fake.primaryWrites);
        assertEquals(copyWrites, fake.copyWrites);
        assertEquals(keep, fake.keepCalls);
    }

    @Test
    public void row1_normal_copyAlreadyEqual_loadWritesNothing() throws Exception {
        String json = arrayOf(acct("n1"), acct("n2"));
        fake.setDisk(json);
        fake.setCopy(json);
        store.load();
        assertNoWrites();
        assertEquals(0, fake.keepCalls);
    }

    @Test
    public void row1_firstRun_noKeyNoFileNoCopy_isNormalAndWritesNothing() {
        Snapshot s = store.load();
        assertEquals(Notice.NONE, s.notice);
        assertEquals(0, s.accounts.size());
        assertTrue(s.canSave);
        assertFalse(s.damagedKept);
        assertNoWrites();
        assertEquals(0, fake.keepCalls);
        assertNull(fake.diskXml);
        assertNull(fake.copy);
        s.accounts.add(acct("x")); // must be a list that can be changed
    }

    // Row 2: no key and no file, copy normal with 1 or more
    @Test
    public void row2_noKeyNoFile_copyNormal_restoresAndRewritesThePrimary() throws Exception {
        String copyJson = arrayOf(acct("k1"), acct("k2"));
        fake.setCopy(copyJson);
        Snapshot s = store.load();
        assertEquals(Notice.RESTORED, s.notice);
        assertIds(s, "k1", "k2");
        assertTrue(s.canSave);
        assertTrue(fake.primaryWrites >= 1);
        fake.reopen();
        Snapshot again = store.load();
        assertEquals(Notice.NONE, again.notice);
        assertIds(again, "k1", "k2");
        assertTrue("nothing damaged, nothing kept", fake.damaged.isEmpty());
    }

    @Test
    public void row2_emptyMapSelfClosing_sameAsNoFile_copyNormal_restores() throws Exception {
        fake.setDiskRaw(XML_HEAD + "<map />\n");
        fake.setCopy(arrayOf(acct("k1")));
        Snapshot s = store.load();
        assertEquals(Notice.RESTORED, s.notice);
        assertIds(s, "k1");
        assertTrue("an empty valid XML is not damage", fake.damaged.isEmpty());
    }

    @Test
    public void row2_emptyMapWithBody_sameAsNoFile_copyNormal_restores() throws Exception {
        fake.setDiskRaw(XML_HEAD + "<map>\n</map>\n");
        fake.setCopy(arrayOf(acct("k1")));
        Snapshot s = store.load();
        assertEquals(Notice.RESTORED, s.notice);
        assertIds(s, "k1");
        assertTrue(fake.damaged.isEmpty());
    }

    @Test
    public void row2_emptyMap_noCopy_isFirstRunAndWritesNothing() {
        fake.setDiskRaw(XML_HEAD + "<map />\n");
        Snapshot s = store.load();
        assertEquals(Notice.NONE, s.notice);
        assertEquals(0, s.accounts.size());
        assertTrue(s.canSave);
        assertNoWrites();
        assertTrue(fake.damaged.isEmpty());
        assertEquals(0, fake.keepCalls);
    }

    @Test
    public void row2_noKeyNoFile_copyWithZeroAccounts_isNormal() {
        fake.setCopy("[]");
        Snapshot s = store.load();
        assertEquals(Notice.NONE, s.notice);
        assertEquals(0, s.accounts.size());
    }

    @Test
    public void row2_restoreCannotRewritePrimary_returnsCopy_copyUntouched_nextLoadRestoresAgain() throws Exception {
        String copyJson = arrayOf(acct("k1"), acct("k2"));
        fake.setCopy(copyJson);
        byte[] before = fake.copy.clone();
        fake.failPrimary = true;
        Snapshot s = store.load();
        assertEquals(Notice.RESTORED, s.notice);
        assertIds(s, "k1", "k2");
        assertArrayEquals(before, fake.copy);
        assertEquals(0, fake.copyWrites);
        fake.reopen();
        fake.failPrimary = false;
        Snapshot again = store.load();
        assertEquals(Notice.RESTORED, again.notice);
        assertIds(again, "k1", "k2");
    }

    @Test
    public void row3_unreadablePrimary_commitFails_returnsCopy_copyUntouched_nextLoadRestoresAgain() throws Exception {
        breakByTruncation(acct("a1"), acct("a2"));
        fake.setCopy(arrayOf(acct("a1"), acct("a2")));
        byte[] before = fake.copy.clone();
        fake.failPrimary = true;
        Snapshot s = store.load();
        assertEquals(Notice.RESTORED, s.notice);
        assertIds(s, "a1", "a2");
        assertArrayEquals(before, fake.copy);
        assertEquals(0, fake.copyWrites);
        fake.reopen();
        fake.failPrimary = false;
        Snapshot again = store.load();
        assertEquals(Notice.RESTORED, again.notice);
        assertIds(again, "a1", "a2");
    }

    // Row 3: primary partial or unreadable, copy normal
    @Test
    public void row3_partialPrimary_copyNormal_mergesById_keepsDamaged_rewritesBoth() throws Exception {
        byte[] original = partialPrimary(acct("p1"), acct("p2"));
        fake.setCopy(arrayOf(acct("c1"), acct("p1")));
        Snapshot s = store.load();
        assertEquals(Notice.RESTORED, s.notice);
        assertIdSet(s, "c1", "p1", "p2");
        assertTrue(s.damagedKept);
        assertTrue(fake.hasDamaged(original));
        assertTrue(fake.primaryWrites >= 1);
        assertNotNull(fake.memKey);
        assertArrayEquals("the copy is the same as the new primary", bytes(fake.memKey), fake.copy);
        fake.reopen();
        Snapshot again = store.load();
        assertEquals(Notice.NONE, again.notice);
        assertIdSet(again, "c1", "p1", "p2");
    }

    @Test
    public void row3_unreadablePrimary_copyNormal_restoresAndKeepsDamaged() throws Exception {
        byte[] original = breakByTruncation(acct("a1"), acct("a2"));
        fake.setCopy(arrayOf(acct("a1"), acct("a2"), acct("a3")));
        Snapshot s = store.load();
        assertEquals(Notice.RESTORED, s.notice);
        assertIds(s, "a1", "a2", "a3");
        assertTrue(s.damagedKept);
        assertEquals(1, fake.damaged.size());
        assertTrue(fake.hasDamaged(original));
        fake.reopen();
        assertEquals(Notice.NONE, store.load().notice);
        assertEquals(1, fake.damaged.size());
    }

    @Test
    public void row3_jsonNotAnArray_copyNormal_restores() throws Exception {
        fake.setDisk("{broken");
        fake.setCopy(arrayOf(acct("a1")));
        Snapshot s = store.load();
        assertEquals(Notice.RESTORED, s.notice);
        assertIds(s, "a1");
        assertTrue(s.damagedKept);
    }

    @Test
    public void row3_keyOnlyInMemory_damagedKeptAsJsonString() throws Exception {
        // The first save failed and the file does not exist: the damaged value is the JSON text.
        String bad = rawArray(elem(acct("p1")), "42");
        fake.setMemoryOnly(bad);
        fake.setCopy(arrayOf(acct("c1")));
        Snapshot s = store.load();
        assertEquals(Notice.RESTORED, s.notice);
        assertTrue(fake.hasDamaged(bytes(bad)));
    }

    @Test
    public void row3_unreadablePrimary_copyWithZeroAccounts_isNormalCopy_restoresToEmpty() throws Exception {
        byte[] original = breakByTruncation(acct("a1"));
        fake.setCopy("[]");
        Snapshot s = store.load();
        assertEquals(Notice.RESTORED, s.notice);
        assertEquals(0, s.accounts.size());
        assertTrue(fake.hasDamaged(original));
        assertTrue(fake.primaryWrites >= 1);
        fake.reopen();
        assertEquals(Notice.NONE, store.load().notice);
    }

    // Row 4: primary partial, copy partial / none / unreadable
    @Test
    public void row4_partial_noCopy_returnsReadablePart_noWrite_keepsDamaged() throws Exception {
        byte[] original = partialPrimary(acct("p1"), acct("p2"));
        byte[] disk = bytes(fake.diskXml);
        Snapshot s = store.load();
        assertEquals(Notice.PARTIAL, s.notice);
        assertIds(s, "p1", "p2");
        assertTrue(s.damagedKept);
        assertTrue(s.canSave);
        assertTrue(fake.hasDamaged(original));
        assertNoWrites();
        assertArrayEquals(disk, bytes(fake.diskXml));
        assertNull(fake.copy);
    }

    @Test
    public void row4_partial_copyPartial_addsCopyOnlyAccounts() throws Exception {
        byte[] original = partialPrimary(acct("p1"), acct("p2"));
        fake.setCopy(rawArray(elem(acct("c1")), "\"str\"", elem(acct("p1"))));
        byte[] copyBefore = fake.copy.clone();
        Snapshot s = store.load();
        assertEquals(Notice.PARTIAL, s.notice);
        assertIdSet(s, "p1", "p2", "c1");
        assertTrue(fake.hasDamaged(original));
        assertNoWrites();
        assertArrayEquals(copyBefore, fake.copy);
    }

    @Test
    public void row4_partial_copyUnreadable_keepsCopyAsWell() throws Exception {
        byte[] original = partialPrimary(acct("p1"), acct("p2"));
        fake.setCopy("not json at all");
        byte[] copyBefore = fake.copy.clone();
        Snapshot s = store.load();
        assertEquals(Notice.PARTIAL, s.notice);
        assertIds(s, "p1", "p2");
        assertTrue(fake.hasDamaged(original));
        assertTrue(fake.hasDamaged(copyBefore));
        assertNoWrites();
        assertArrayEquals(copyBefore, fake.copy);
    }

    // Row 5: primary unreadable, copy partial
    @Test
    public void row5_unreadable_copyPartial_returnsCopyReadablePart() throws Exception {
        byte[] original = breakByTruncation(acct("a1"), acct("a2"));
        fake.setCopy(rawArray(elem(acct("c1")), "null", elem(acct("c2"))));
        Snapshot s = store.load();
        assertEquals(Notice.PARTIAL, s.notice);
        assertIds(s, "c1", "c2");
        assertTrue(s.damagedKept);
        assertTrue(fake.hasDamaged(original));
        assertNoWrites();
    }

    // Row 6: no key and no file, copy partial
    @Test
    public void row6_noKeyNoFile_copyPartial_returnsCopyReadablePart_keepsCopy() throws Exception {
        fake.setCopy(rawArray(elem(acct("c1")), "42", elem(acct("c2"))));
        byte[] copyBefore = fake.copy.clone();
        Snapshot s = store.load();
        assertEquals(Notice.PARTIAL, s.notice);
        assertIds(s, "c1", "c2");
        assertTrue(s.damagedKept);
        assertTrue(fake.hasDamaged(copyBefore));
        assertNoWrites();
    }

    // Row 7: no key and no file, copy unreadable
    @Test
    public void row7_noKeyNoFile_copyUnreadable_zeroAccounts_keepsCopy() throws Exception {
        fake.setCopy("garbage {{{");
        byte[] copyBefore = fake.copy.clone();
        Snapshot s = store.load();
        assertEquals(Notice.UNREADABLE, s.notice);
        assertEquals(0, s.accounts.size());
        assertTrue(s.damagedKept);
        assertTrue(s.canSave);
        assertTrue(fake.hasDamaged(copyBefore));
        assertEquals("the primary is not written", 0, fake.primaryWrites);
    }

    // Row 8: primary unreadable, copy none / unreadable
    @Test
    public void row8_unreadable_noCopy_zeroAccounts_keepsXml_doesNotWritePrimary() throws Exception {
        byte[] original = breakByTruncation(acct("a1"), acct("a2"));
        Snapshot s = store.load();
        assertEquals(Notice.UNREADABLE, s.notice);
        assertEquals(0, s.accounts.size());
        assertTrue(s.damagedKept);
        assertTrue(fake.hasDamaged(original));
        assertNoWrites();
        assertArrayEquals(original, bytes(fake.diskXml));
    }

    @Test
    public void row8_unreadable_copyUnreadable_keepsXmlAndCopy() throws Exception {
        byte[] original = breakByTruncation(acct("a1"), acct("a2"));
        fake.setCopy("garbage {{{");
        byte[] copyBefore = fake.copy.clone();
        Snapshot s = store.load();
        assertEquals(Notice.UNREADABLE, s.notice);
        assertEquals(0, s.accounts.size());
        assertTrue(fake.hasDamaged(original));
        assertTrue(fake.hasDamaged(copyBefore));
        assertNoWrites();
        assertArrayEquals(original, bytes(fake.diskXml));
    }

    // Details in the work order
    @Test
    public void partialWithZeroReadable_isUnreadable() throws Exception {
        fake.setDisk("[42]");
        Snapshot s = store.load();
        assertEquals(Notice.UNREADABLE, s.notice);
        assertEquals(0, s.accounts.size());
        assertTrue(s.damagedKept);
    }

    @Test
    public void elementsThatAreNotAccounts_areNotReadable() throws Exception {
        fake.setDisk(rawArray(elem(acct("ok1")), "42", "\"text\"", "null", "{}",
                "{\"id\":\"no-secret\"}", "{\"id\":\"null-secret\",\"secret\":null}", elem(acct("ok2"))));
        Snapshot s = store.load();
        assertEquals(Notice.PARTIAL, s.notice);
        assertIds(s, "ok1", "ok2");
    }

    @Test
    public void jsonNotAnArray_isUnreadable() {
        fake.setDisk("{broken");
        Snapshot s = store.load();
        assertEquals(Notice.UNREADABLE, s.notice);
        assertEquals(0, s.accounts.size());
        assertTrue(s.damagedKept);
    }

    @Test
    public void badUnicodeEscape_doesNotCrash() {
        fake.setDisk("[{\"id\":\"x\",\"secret\":\"\\uZZZZ\"}]");
        Snapshot s = store.load();
        assertEquals(Notice.UNREADABLE, s.notice);
        assertEquals(0, s.accounts.size());
    }

    // =========================== 3. B shape: two good ones stay, one more makes three

    @Test
    public void shapeB_twoGoodStay_addMakesThree_andNextLoadIsNormal() throws Exception {
        partialPrimary(acct("b1"), acct("b2"));
        Snapshot first = store.load();
        assertIds(first, "b1", "b2");
        assertTrue(store.add(acct("b3")));
        fake.reopen();
        Snapshot s = store.load();
        assertEquals(Notice.NONE, s.notice);
        assertIdSet(s, "b1", "b2", "b3");
        assertEquals(1, fake.damaged.size());
    }

    // ============================== 4. keeping the damaged data fails: refuse to save

    private void assertSavingIsRefused(Snapshot s, String existingId, byte[] disk, byte[] copyBefore)
            throws Exception {
        assertFalse(s.canSave);
        assertFalse(s.damagedKept);
        assertEquals("primary writes", 0, fake.primaryWrites);
        assertEquals("copy writes", 0, fake.copyWrites);
        assertArrayEquals(disk, bytes(fake.diskXml));
        if (copyBefore == null) {
            assertNull(fake.copy);
        } else {
            assertArrayEquals(copyBefore, fake.copy);
        }
        assertFalse(store.save(new ArrayList<Account>(s.accounts)));
        assertFalse(store.add(acct("new")));
        assertEquals(DeleteResult.SAVE_FAILED, store.delete(existingId));
        assertEquals(DeleteResult.NOT_FOUND, store.delete("no-such-id"));
        assertEquals("still nothing written", 0, fake.primaryWrites);
        assertEquals(0, fake.copyWrites);
        assertArrayEquals(disk, bytes(fake.diskXml));
    }

    @Test
    public void keepFails_partialPrimary_returnsReadableOnes_refusesSaving() throws Exception {
        partialPrimary(acct("p1"), acct("p2"));
        byte[] disk = bytes(fake.diskXml);
        fake.failKeep = true;
        Snapshot s = store.load();
        assertIds(s, "p1", "p2");
        assertSavingIsRefused(s, "p1", disk, null);
    }

    @Test
    public void keepFails_unreadablePrimary_copyNormal_returnsCopy_refusesSaving() throws Exception {
        breakByTruncation(acct("a1"), acct("a2"));
        fake.setCopy(arrayOf(acct("a1"), acct("a2")));
        byte[] disk = bytes(fake.diskXml);
        byte[] copyBefore = fake.copy.clone();
        fake.failKeep = true;
        Snapshot s = store.load();
        assertIds(s, "a1", "a2");
        assertSavingIsRefused(s, "a1", disk, copyBefore);
    }

    @Test
    public void keepFails_unreadablePrimary_noCopy_zeroAccounts_refusesSaving() throws Exception {
        breakByTruncation(acct("a1"), acct("a2"));
        byte[] disk = bytes(fake.diskXml);
        fake.failKeep = true;
        Snapshot s = store.load();
        assertEquals(0, s.accounts.size());
        assertEquals(Notice.UNREADABLE, s.notice);
        assertFalse(s.canSave);
        assertFalse(store.add(acct("new")));
        assertEquals(0, fake.primaryWrites);
        assertArrayEquals(disk, bytes(fake.diskXml));
    }

    // ================================================ 5. commit() fails

    @Test
    public void commitFails_nextListIsTheOldOne_copyUntouched() throws Exception {
        String json = arrayOf(acct("d1"), acct("d2"));
        fake.setDisk(json);
        fake.setCopy(json);
        byte[] disk = bytes(fake.diskXml);
        byte[] copyBefore = fake.copy.clone();
        fake.failPrimary = true;
        assertFalse(store.add(acct("lost")));
        assertIds(store.load(), "d1", "d2"); // memory was put back
        fake.reopen();
        assertIds(store.load(), "d1", "d2"); // and the disk was never changed
        assertEquals(0, fake.copyWrites);
        assertArrayEquals(copyBefore, fake.copy);
        assertArrayEquals(disk, bytes(fake.diskXml));
    }

    @Test
    public void commitFails_save_returnsFalse() throws Exception {
        String json = arrayOf(acct("d1"), acct("d2"));
        fake.setDisk(json);
        fake.setCopy(json);
        fake.failPrimary = true;
        List<Account> three = new ArrayList<Account>(store.load().accounts);
        three.add(acct("d3"));
        assertFalse(store.save(three));
        assertIds(store.load(), "d1", "d2");
        assertEquals(0, fake.copyWrites);
    }

    @Test
    public void commitFails_delete_isSaveFailed_andTheAccountStays() throws Exception {
        String json = arrayOf(acct("d1"), acct("d2"));
        fake.setDisk(json);
        fake.setCopy(json);
        fake.failPrimary = true;
        assertEquals(DeleteResult.SAVE_FAILED, store.delete("d1"));
        assertIds(store.load(), "d1", "d2");
        fake.reopen();
        assertIds(store.load(), "d1", "d2");
        assertEquals(0, fake.copyWrites);
    }

    @Test
    public void commitFailsOnce_thenSucceeds_nextListIsTheOldOne() throws Exception {
        String json = arrayOf(acct("d1"), acct("d2"));
        fake.setDisk(json);
        fake.setCopy(json);
        fake.failPrimaryNext = 1;
        assertFalse(store.add(acct("lost")));
        fake.failPrimaryNext = 0;
        assertIds(store.load(), "d1", "d2");
        assertTrue(store.add(acct("kept")));
        fake.reopen();
        assertIdSet(store.load(), "d1", "d2", "kept");
    }

    @Test
    public void commitFails_whenNothingWasSavedYet_keyGoesBackToMissing() throws Exception {
        fake.failPrimary = true;
        assertFalse(store.add(acct("lost")));
        assertNull("the key must not stay in memory", fake.readPrimary());
        Snapshot s = store.load();
        assertEquals(0, s.accounts.size());
        assertEquals(Notice.NONE, s.notice);
        assertEquals(0, fake.copyWrites);
        assertNull(fake.copy);
        fake.reopen();
        assertEquals(0, store.load().accounts.size());
    }

    // ==================================== 6. primary written, copy fails: still success

    @Test
    public void copyFails_addIsStillTrue_nextLoadRepairsTheCopy() throws Exception {
        String json = arrayOf(acct("e1"), acct("e2"));
        fake.setDisk(json);
        fake.setCopy(json);
        fake.failCopy = true;
        assertTrue(store.add(acct("e3")));
        assertNotNull(fake.memKey);
        assertFalse("the copy is behind", Arrays.equals(bytes(fake.memKey), fake.copy));
        fake.failCopy = false;
        fake.reopen();
        Snapshot s = store.load();
        assertEquals(Notice.NONE, s.notice);
        assertIdSet(s, "e1", "e2", "e3");
        assertArrayEquals(bytes(fake.memKey), fake.copy);
    }

    @Test
    public void copyFailsOnce_save_isTrue_andTheCopyWasTried() throws Exception {
        String json = arrayOf(acct("e1"));
        fake.setDisk(json);
        fake.setCopy(json);
        fake.failCopyNext = 1;
        List<Account> list = new ArrayList<Account>();
        list.add(acct("e1"));
        list.add(acct("e2"));
        assertTrue(store.save(list));
        assertTrue("the copy write was tried", fake.copyWrites >= 1);
        fake.reopen();
        assertIdSet(store.load(), "e1", "e2");
    }

    // ================================================ 7. delete removes from both

    @Test
    public void delete_removesFromPrimaryAndCopy() throws Exception {
        String json = arrayOf(acct("x1"), acct("x2"));
        fake.setDisk(json);
        fake.setCopy(json);
        assertEquals(DeleteResult.DELETED, store.delete("x1"));
        fake.reopen();
        Snapshot s = store.load();
        assertEquals(Notice.NONE, s.notice);
        assertIds(s, "x2");
        assertNotNull(fake.copy);
        assertArrayEquals(bytes(fake.memKey), fake.copy);
        assertFalse(new String(fake.copy, UTF8).contains("x1"));
    }

    @Test
    public void delete_unknownId_isNotFound_andWritesNothing() throws Exception {
        String json = arrayOf(acct("x1"));
        fake.setDisk(json);
        fake.setCopy(json);
        assertEquals(DeleteResult.NOT_FOUND, store.delete("nope"));
        assertNoWrites();
    }

    @Test
    public void delete_lastAccount_copyBecomesEmptyToo() throws Exception {
        String json = arrayOf(acct("x1"));
        fake.setDisk(json);
        fake.setCopy(json);
        assertEquals(DeleteResult.DELETED, store.delete("x1"));
        assertEquals(0, store.load().accounts.size());
        assertFalse(new String(fake.copy, UTF8).contains("x1"));
        // and the deleted one does not come back from the copy
        fake.reopen();
        assertEquals(0, store.load().accounts.size());
    }

    @Test
    public void delete_copyFails_stillDeleted() throws Exception {
        String json = arrayOf(acct("x1"), acct("x2"));
        fake.setDisk(json);
        fake.setCopy(json);
        fake.failCopy = true;
        assertEquals(DeleteResult.DELETED, store.delete("x1"));
        assertTrue("the copy write was tried", fake.copyWrites >= 1);
        fake.reopen();
        assertIds(store.load(), "x2");
    }

    // ============================== 8. the same damaged content is kept only once

    @Test
    public void sameDamagedContentTwice_oneKeptFile_valueNotAccount() throws Exception {
        fake.setDisk("[42]");
        store.load();
        fake.reopen();
        store.load();
        assertEquals(1, fake.damaged.size());
    }

    @Test
    public void sameDamagedContentTwice_oneKeptFile_truncatedXml() throws Exception {
        breakByTruncation(acct("a1"), acct("a2"));
        store.load();
        fake.reopen();
        store.load();
        store.load();
        assertEquals(1, fake.damaged.size());
    }

    @Test
    public void sameDamagedContentTwice_oneKeptFile_partial() throws Exception {
        partialPrimary(acct("p1"), acct("p2"));
        store.load();
        store.load();
        assertEquals(1, fake.damaged.size());
    }

    // ================================ 9. what 1.1.1 wrote is read as it is

    @Test
    public void json111_withoutCopy_isRead_andACopyIsMade() {
        String json = "[{\"id\":\"id-1\",\"label\":\"Example:alice\",\"issuer\":\"Example\",\"secret\":\""
                + SECRET + "\",\"digits\":6,\"periodSeconds\":30,\"algorithm\":\"HmacSHA1\","
                + "\"createdAt\":1700000000000}]";
        fake.setDisk(json);
        Snapshot s = store.load();
        assertEquals(Notice.NONE, s.notice);
        assertEquals(1, s.accounts.size());
        Account a = s.accounts.get(0);
        assertEquals("id-1", a.getId());
        assertEquals("Example:alice", a.getLabel());
        assertEquals(SECRET, a.getSecret());
        assertEquals(1700000000000L, a.getCreatedAt());
        assertArrayEquals(bytes(json), fake.copy);
        assertEquals("the primary stays as it was", XML_HEAD_FOR(json), fake.diskXml);
    }

    private static String XML_HEAD_FOR(String json) {
        return FakeBackend.xml(json);
    }

    @Test
    public void copyIsTheUtf8BytesOfThePrimaryString_withJapaneseLabel() throws Exception {
        Account a = new Account("j1", "\u65e5\u672c\u8a9e\u306e\u30e9\u30d9\u30eb", "\u767a\u884c\u5143",
                SECRET, 6, 30, "HmacSHA1", 1700000000000L);
        String json = arrayOf(a);
        fake.setDisk(json);
        store.load();
        assertArrayEquals(json.getBytes(UTF8), fake.copy);
    }

    // =============================== 10. empty string in accounts_json

    @Test
    public void emptyString_noCopy_isUnreadable_andOneAddMakesOne() throws Exception {
        fake.setDisk("");
        Snapshot s = store.load();
        assertEquals(Notice.UNREADABLE, s.notice);
        assertEquals(0, s.accounts.size());
        assertTrue(store.add(acct("new")));
        fake.reopen();
        Snapshot after = store.load();
        assertEquals(Notice.NONE, after.notice);
        assertIds(after, "new");
    }

    @Test
    public void emptyString_withCopy_restores() throws Exception {
        fake.setDisk("");
        fake.setCopy(arrayOf(acct("c1"), acct("c2")));
        Snapshot s = store.load();
        assertEquals(Notice.RESTORED, s.notice);
        assertIds(s, "c1", "c2");
        assertTrue(store.add(acct("new")));
        assertIdSet(store.load(), "c1", "c2", "new");
    }

    // ============================= 11. the real files (FileBackend, a temporary folder)

    private AccountStore.FileBackend fileBackend(File dir) {
        return new AccountStore.FileBackend(dir) {
            public String readPrimary() {
                return null;
            }

            public boolean writePrimary(String json) {
                return true;
            }

            public boolean primaryFileExists() {
                return false;
            }

            public byte[] readPrimaryFile() throws IOException {
                return new byte[0];
            }
        };
    }

    private List<String> names(File dir) {
        String[] list = dir.list();
        List<String> out = new ArrayList<String>(Arrays.asList(list == null ? new String[0] : list));
        java.util.Collections.sort(out);
        return out;
    }

    @Test
    public void file_readCopy_isNullWhenThereIsNone() throws Exception {
        assertNull(fileBackend(tmp.getRoot()).readCopy());
    }

    @Test
    public void file_writeCopyTwice_laterContentWins_noTempFileLeft() throws Exception {
        AccountStore.FileBackend b = fileBackend(tmp.getRoot());
        b.writeCopy(bytes("first"));
        b.writeCopy(bytes("second \u65e5\u672c"));
        assertArrayEquals(bytes("second \u65e5\u672c"), b.readCopy());
        assertEquals(Arrays.asList("accounts_copy.json"), names(tmp.getRoot()));
        assertEquals("accounts_copy.json", AccountStore.FileBackend.COPY_NAME);
        assertArrayEquals(bytes("second \u65e5\u672c"), new FileBackendReader().read(
                new File(tmp.getRoot(), "accounts_copy.json")));
    }

    @Test
    public void file_writeCopy_toAnEmptyData_isReadBackEmpty() throws Exception {
        AccountStore.FileBackend b = fileBackend(tmp.getRoot());
        b.writeCopy(bytes("data"));
        b.writeCopy(new byte[0]);
        assertArrayEquals(new byte[0], b.readCopy());
    }

    @Test
    public void file_keepDamaged_sameContentTwice_isOneFile() throws Exception {
        AccountStore.FileBackend b = fileBackend(tmp.getRoot());
        b.keepDamaged(bytes("broken one"));
        b.keepDamaged(bytes("broken one"));
        List<String> names = names(tmp.getRoot());
        assertEquals(names.toString(), 1, names.size());
        assertTrue(names.get(0), names.get(0).matches("accounts_damaged_\\d+\\.bin"));
        assertArrayEquals(bytes("broken one"),
                new FileBackendReader().read(new File(tmp.getRoot(), names.get(0))));
    }

    @Test
    public void file_keepDamaged_differentContent_twoFiles_evenInTheSameMillisecond() throws Exception {
        AccountStore.FileBackend b = fileBackend(tmp.getRoot());
        int n = 6;
        for (int i = 0; i < n; i++) {
            b.keepDamaged(bytes("broken " + i));
        }
        List<String> names = names(tmp.getRoot());
        assertEquals(names.toString(), n, names.size());
        Set<String> contents = new HashSet<String>();
        for (int i = 0; i < names.size(); i++) {
            assertTrue(names.get(i), names.get(i).matches("accounts_damaged_\\d+\\.bin"));
            contents.add(new String(new FileBackendReader().read(new File(tmp.getRoot(), names.get(i))), UTF8));
        }
        for (int i = 0; i < n; i++) {
            assertTrue("broken " + i, contents.contains("broken " + i));
        }
    }

    @Test
    public void file_keepDamaged_doesNotTouchTheCopy() throws Exception {
        AccountStore.FileBackend b = fileBackend(tmp.getRoot());
        b.writeCopy(bytes("the copy"));
        b.keepDamaged(bytes("broken"));
        assertArrayEquals(bytes("the copy"), b.readCopy());
        assertEquals(2, names(tmp.getRoot()).size());
    }

    /** Reads a whole file (test side, any Java is fine). */
    private static final class FileBackendReader {
        byte[] read(File f) throws IOException {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[1024];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                return out.toByteArray();
            } finally {
                in.close();
            }
        }
    }
}
