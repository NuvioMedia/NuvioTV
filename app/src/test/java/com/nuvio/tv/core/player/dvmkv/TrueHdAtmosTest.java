package com.nuvio.tv.core.player.dvmkv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.Format;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import org.junit.Test;

public class TrueHdAtmosTest {
  private static final byte[] ATMOS =
      hex("f8726fba0017804fb7521000000087ef43fc00004aefe307e3011fc6fc0053da");
  private static final byte[] PLAIN =
      hex("f8726fba0017804fb75200000000879c307c00003f1fe307e30036c8");
  private static final byte[] FIVE_ONE =
      hex("f8726fba0007800fb752000000008c7f203c0000000000000000e4d1");
  private static final Format TRUEHD =
      new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_TRUEHD).setChannelCount(8).build();

  @Test
  public void correctsBothDirectionsOfIncorrectMatroskaChannelCount() {
    Format declaredSix = TRUEHD.buildUpon().setChannelCount(6).build();
    assertEquals(8, TrueHdAtmos.refineFormat(declaredSix, PLAIN, 0, PLAIN.length).channelCount);
    assertEquals(6, refine(FIVE_ONE, 0, FIVE_ONE.length).channelCount);
    assertSame(declaredSix, TrueHdAtmos.refineFormat(declaredSix, FIVE_ONE, 0, FIVE_ONE.length));
  }

  @Test
  public void parsesFiveBitFallbackChannelMapUsingMlpSpecBitOffsets() {
    // Build a checksum-valid 28-byte TrueHD major sync with 13-bit map = 0, substreams = 2,
    // and 5-bit map = 0x0f (L/R + C + LFE + Ls/Rs = 6ch) in low 4 bits of byte 5 + MSB of byte 6,
    // while setting channel_modifier_thd_stream2 (bits 6..5 of byte 6) to 0b11 to verify those bits
    // are NOT misread into the 5-bit channel map.
    byte[] header = new byte[28];
    header[0] = (byte) 0xf8;
    header[1] = 0x72;
    header[2] = 0x6f;
    header[3] = (byte) 0xba;
    header[5] = 0x07; // low 4 bits = 0111 -> shifted << 1 = 01110
    header[6] = (byte) 0xe0; // MSB = 1 (bit 0 of 5-bit map -> 0x0f = 6ch), bits 6..5 = 11, 13-bit map = 0
    header[7] = 0x00;
    header[16] = 0x20; // substreams = 2
    writeMajorSyncChecksum(header);

    Format declaredEight = TRUEHD.buildUpon().setChannelCount(8).build();
    Format refined = TrueHdAtmos.refineFormat(declaredEight, header, 0, header.length);
    assertEquals(6, refined.channelCount);
    assertFalse(TrueHdAtmos.isPresent(refined));
  }

  @Test
  public void identifiesSpatialPresentationFromRealHeader() {
    assertTrue(TrueHdAtmos.isPresent(refine(ATMOS, 0, ATMOS.length)));
    assertSame(TRUEHD, refine(PLAIN, 0, PLAIN.length));
  }

  @Test
  public void refusesTruncatedCorruptAndMlpHeaders() {
    for (int limit = 0; limit < ATMOS.length; limit++) {
      assertNull(refine(ATMOS, 0, limit));
    }
    byte[] corrupt = ATMOS.clone();
    corrupt[17] ^= 1;
    assertNull(refine(corrupt, 0, corrupt.length));
    corrupt = ATMOS.clone();
    corrupt[3] = (byte) 0xbb;
    assertNull(refine(corrupt, 0, corrupt.length));
    assertNull(refine(ATMOS, -1, ATMOS.length));
    assertNull(refine(ATMOS, 0, ATMOS.length + 1));
  }

  @Test
  public void scansPastMinorFramesAndRespectsSlice() {
    byte[] packet = new byte[ATMOS.length + 50];
    System.arraycopy(ATMOS, 0, packet, 50, ATMOS.length);
    assertTrue(TrueHdAtmos.isPresent(refine(packet, 4, packet.length)));
    assertNull(refine(packet, 51, packet.length));
    assertNull(refine(packet, 0, 50));
  }

  @Test
  public void refinesAtmosAndChannelsPreservingMimeAndExistingMetadata() {
    Metadata metadata = new Metadata(new TrueHdTestTag());
    Format source =
        TRUEHD
            .buildUpon()
            .setChannelCount(6)
            .setSampleRate(48000)
            .setMetadata(metadata)
            .build();
    Format refined = TrueHdAtmos.refineFormat(source, ATMOS, 0, ATMOS.length);
    assertTrue(TrueHdAtmos.isPresent(refined));
    assertFalse(TrueHdAtmos.isPresent(source));
    assertEquals(MimeTypes.AUDIO_TRUEHD, refined.sampleMimeType);
    assertEquals(8, refined.channelCount);
    assertEquals(metadata.get(0), refined.metadata.get(0));
    assertSame(refined, TrueHdAtmos.refineFormat(refined, ATMOS, 0, ATMOS.length));
    assertFalse(
        TrueHdAtmos.isPresent(refined.buildUpon().setSampleMimeType(MimeTypes.AUDIO_E_AC3).build()));
  }

  private static Format refine(byte[] data, int offset, int limit) {
    return TrueHdAtmos.refineFormat(TRUEHD, data, offset, limit);
  }

  private static void writeMajorSyncChecksum(byte[] data) {
    int crc = 0;
    for (int i = 0; i < data.length - 4; i++) {
      crc ^= (data[i] & 0xff) << 8;
      for (int bit = 0; bit < 8; bit++) {
        crc = ((crc << 1) ^ ((crc & 0x8000) != 0 ? 0x002d : 0)) & 0xffff;
      }
    }
    crc = ((crc >>> 8) | (crc << 8)) & 0xffff;
    int xorWord = (data[data.length - 4] & 0xff) | ((data[data.length - 3] & 0xff) << 8);
    int expected = crc ^ xorWord;
    data[data.length - 2] = (byte) (expected & 0xff);
    data[data.length - 1] = (byte) ((expected >> 8) & 0xff);
  }

  private static byte[] hex(String value) {
    byte[] bytes = new byte[value.length() / 2];
    for (int i = 0; i < bytes.length; i++) {
      bytes[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
    }
    return bytes;
  }

  private static final class TrueHdTestTag implements Metadata.Entry {}
}
