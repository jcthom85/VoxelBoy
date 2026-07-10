package com.voxelboy;

import java.util.Locale;
import java.util.zip.CRC32;

final class RomInfo {
    final String fileName;
    final String title;
    final long crc32;
    final boolean colorCapable;

    private RomInfo(String fileName, String title, long crc32, boolean colorCapable) {
        this.fileName = fileName;
        this.title = title;
        this.crc32 = crc32;
        this.colorCapable = colorCapable;
    }

    static RomInfo fromBytes(String fileName, byte[] rom) {
        CRC32 crc = new CRC32();
        crc.update(rom);
        String title = readTitle(rom);
        boolean color = rom.length > 0x143 && ((rom[0x143] & 0xFF) == 0x80 || (rom[0x143] & 0xFF) == 0xC0);
        return new RomInfo(fileName, title, crc.getValue(), color);
    }

    String stableBaseName() {
        String name = fileName == null || fileName.isEmpty() ? title : fileName;
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        return name.replaceAll("[^A-Za-z0-9._-]+", "_");
    }

    private static String readTitle(byte[] rom) {
        if (rom.length <= 0x134) {
            return "Unknown ROM";
        }
        int end = Math.min(rom.length, 0x144);
        StringBuilder out = new StringBuilder();
        for (int i = 0x134; i < end; i++) {
            int value = rom[i] & 0xFF;
            if (value == 0) {
                break;
            }
            if (value >= 32 && value <= 126) {
                out.append((char) value);
            }
        }
        String title = out.toString().trim();
        return title.isEmpty() ? "Unknown ROM" : title.toUpperCase(Locale.US);
    }
}
