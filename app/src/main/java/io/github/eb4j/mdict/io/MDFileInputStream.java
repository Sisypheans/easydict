/*
 * MD4J, a parser library for MDict format.
 * Copyright (C) 2021 Hiroshi Miura.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package io.github.eb4j.mdict.io;

import org.jetbrains.annotations.NotNull;

import java.io.EOFException;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/**
 * 基于 FileChannel 的随机访问流：既可以从路径打开，也可以直接使用
 * 由 ContentResolver 返回的文件描述符，从而避免把词典文件复制到应用目录。
 */
public class MDFileInputStream extends MDInputStream implements AutoCloseable {

    private final FileChannel channel;
    private final ByteBuffer single = ByteBuffer.allocate(1);

    public MDFileInputStream(@NotNull final String filename) throws IOException {
        this(new RandomAccessFile(filename, "r").getChannel());
    }

    /** 直接读取外部文件描述符；调用方需保证 fd 在流关闭前保持有效。 */
    public MDFileInputStream(@NotNull final FileDescriptor fd) {
        this(new FileInputStream(fd).getChannel());
    }

    private MDFileInputStream(final FileChannel channel) {
        this.channel = channel;
    }

    public void seek(final long pos) throws IOException {
        channel.position(pos);
    }

    public long tell() throws IOException {
        return channel.position();
    }

    public int read() throws IOException {
        synchronized (single) {
            single.clear();
            int read = channel.read(single);
            if (read <= 0) {
                return -1;
            }
            single.flip();
            return single.get() & 0xFF;
        }
    }

    public void readFully(@NotNull final byte[] b) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(b);
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer);
            if (read < 0) {
                throw new EOFException();
            }
        }
    }

    public int read(@NotNull final byte[] b) throws IOException {
        return channel.read(ByteBuffer.wrap(b));
    }

    public int read(@NotNull final byte[] b, final int off, final int len) throws IOException {
        if (len == 0) {
            return 0;
        }
        return channel.read(ByteBuffer.wrap(b, off, len));
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }

    public void skip(final int i) throws IOException {
        readFully(new byte[i]);
    }
}
