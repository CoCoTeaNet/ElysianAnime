package net.cocotea.elysiananime.api.anime.media;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.channels.ClosedChannelException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MediaStreamerTest {

    @Test
    void solonWriteBufferClosedIsClientAbort() {
        // 生产日志里的原始形态：RuntimeException 包着 IOException
        RuntimeException e = new RuntimeException(new IOException("writeBuffer has closed"));
        assertTrue(MediaStreamer.isClientAbort(e));
    }

    @Test
    void solonOutputStreamClosedIsClientAbort() {
        // 本地 smarthttp 通道实测形态：双层 RuntimeException
        RuntimeException e = new RuntimeException(new RuntimeException("OutputStream has closed"));
        assertTrue(MediaStreamer.isClientAbort(e));
    }

    @Test
    void brokenPipeIsClientAbort() {
        assertTrue(MediaStreamer.isClientAbort(new IOException("Broken pipe")));
        assertTrue(MediaStreamer.isClientAbort(new IOException("Connection reset by peer")));
        assertTrue(MediaStreamer.isClientAbort(new IOException("An established connection was aborted")));
    }

    @Test
    void closedChannelIsClientAbort() {
        assertTrue(MediaStreamer.isClientAbort(new ClosedChannelException()));
        assertTrue(MediaStreamer.isClientAbort(new IOException(new ClosedChannelException())));
    }

    @Test
    void deepCauseChainIsDetected() {
        Throwable e = new RuntimeException("outer", new IllegalStateException("mid",
                new IOException("writeBuffer has closed")));
        assertTrue(MediaStreamer.isClientAbort(e));
    }

    @Test
    void realFailureIsNotClientAbort() {
        assertFalse(MediaStreamer.isClientAbort(new IOException("Permission denied")));
        assertFalse(MediaStreamer.isClientAbort(new IOException()));
        assertFalse(MediaStreamer.isClientAbort(new NullPointerException()));
    }
}
