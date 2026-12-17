package vip.mate.wiki.service;

import jakarta.servlet.MultipartConfigElement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import vip.mate.exception.MateClawException;
import vip.mate.wiki.WikiProperties;
import vip.mate.wiki.model.WikiRawMaterialEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static vip.mate.wiki.service.WikiPdfUploadService.*;

class WikiPdfUploadServiceTest {
    @TempDir Path dir;
    private final WikiRawMaterialService materials = mock(WikiRawMaterialService.class);
    private WikiPdfUploadService service;
    private final byte[] pdf = new byte[8_987_100];
    private final Upload owner = new Upload(42, "member", "教材.pdf", pdf.length, "standard", false);

    @BeforeEach void setup() {
        WikiProperties properties = new WikiProperties();
        properties.setUploadDir(dir.toString());
        service = new WikiPdfUploadService(materials, properties,
                new MultipartConfigElement("", 10_000_000, 20_000_000, 0));
        new java.util.Random(42).nextBytes(pdf);
        System.arraycopy("%PDF-1.7".getBytes(), 0, pdf, 0, 8);
    }
    @AfterEach void cleanup() { service.close(); }

    private MockMultipartFile part(int offset) {
        return new MockMultipartFile("file", Arrays.copyOfRange(pdf, offset, Math.min(offset + PART_SIZE, pdf.length)));
    }

    @Test void assemblesFivePartsOnceWithOriginalDigest() throws Exception {
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pdf));
        var raw = new WikiRawMaterialEntity();
        when(materials.addFile(eq(42L), eq("教材.pdf"), eq("pdf"), eq("application/pdf"), anyString(),
                eq((long)pdf.length), eq(digest), eq("standard"), eq(false))).thenAnswer(inv -> {
                    assertArrayEquals(pdf, Files.readAllBytes(Path.of((String) inv.getArgument(4))));
                    return raw;
                });
        String id = null;
        for (int offset = 0; offset < 4 * PART_SIZE; offset += PART_SIZE) {
            var ack = (Map<?, ?>)service.append(owner, id, offset, part(offset));
            id = (String)ack.get("uploadId");
            assertEquals((long)offset + PART_SIZE, ack.get("nextOffset"));
            verifyNoInteractions(materials);
        }
        String key = id;
        assertSame(raw, service.append(owner, key, 4 * PART_SIZE, part(4 * PART_SIZE)));
        assertThrows(MateClawException.class, () -> service.append(owner, key, 4 * PART_SIZE, part(4 * PART_SIZE)));
    }

    @Test void rejectsCrossOwnerAndCrossLibraryPartsAndOutOfOrder() throws Exception {
        String key = (String)((Map<?,?>)service.append(owner, null, 0, part(0))).get("uploadId");
        for (Upload other : new Upload[]{
                new Upload(42, "second", owner.title(), pdf.length, "standard", false),
                new Upload(43, owner.user(), owner.title(), pdf.length, "standard", false)}) {
            assertThrows(MateClawException.class, () -> service.append(other, key, PART_SIZE, part(PART_SIZE)));
        }
        assertThrows(MateClawException.class, () -> service.append(owner, key, 2 * PART_SIZE, part(2 * PART_SIZE)));
        service.close();
        assertThrows(MateClawException.class, () -> service.append(owner, key, PART_SIZE, part(PART_SIZE)));
        verifyNoInteractions(materials);
    }

    @Test void refusesExcessLengthAndBadHeader() {
        var large = new Upload(42, owner.user(), owner.title(), 10_000_001, "standard", false);
        assertThrows(MateClawException.class, () -> service.append(large, null, 0, part(0)));
        pdf[0] = 0;
        assertThrows(MateClawException.class, () -> service.append(owner, null, 0, part(0)));
        verifyNoInteractions(materials);
    }
}
