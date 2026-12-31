package com.jobhunter.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

/** For tests: checks that only the owner of a file or folder may open it (see PrivateFolder.restrictToOwner). */
public final class OwnerOnlyCheck {

    private OwnerOnlyCheck() {}

    /** Windows: a single access rule, allowing the owner. Linux / macOS: exactly these permission letters. */
    public static void assertOwnerOnly(Path path, String posixPermissions) throws IOException {
        AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (acl != null) {
            List<AclEntry> entries = acl.getAcl();
            assertThat(entries).as("access rules of " + path).hasSize(1);
            assertThat(entries.get(0).type()).isEqualTo(AclEntryType.ALLOW);
            assertThat(entries.get(0).principal()).isEqualTo(acl.getOwner());
            return;
        }
        PosixFileAttributeView posix = Files.getFileAttributeView(path, PosixFileAttributeView.class);
        assertThat(PosixFilePermissions.toString(posix.readAttributes().permissions())).isEqualTo(posixPermissions);
    }
}
