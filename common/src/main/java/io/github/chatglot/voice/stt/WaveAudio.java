package io.github.chatglot.voice.stt;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class WaveAudio {
    private static final int SAMPLE_RATE = 16_000;
    private static final int HEADER_BYTES = 44;

    private WaveAudio() {
    }

    public static byte[] mono16BitPcm(short[] samples) {
        int dataLength = samples.length * Short.BYTES;
        ByteBuffer wave = ByteBuffer.allocate(HEADER_BYTES + dataLength).order(ByteOrder.LITTLE_ENDIAN);
        wave.put(new byte[] {'R', 'I', 'F', 'F'});
        wave.putInt(36 + dataLength);
        wave.put(new byte[] {'W', 'A', 'V', 'E', 'f', 'm', 't', ' '});
        wave.putInt(16);
        wave.putShort((short) 1);
        wave.putShort((short) 1);
        wave.putInt(SAMPLE_RATE);
        wave.putInt(SAMPLE_RATE * Short.BYTES);
        wave.putShort((short) Short.BYTES);
        wave.putShort((short) 16);
        wave.put(new byte[] {'d', 'a', 't', 'a'});
        wave.putInt(dataLength);
        for (short sample : samples) {
            wave.putShort(sample);
        }
        return wave.array();
    }
}
