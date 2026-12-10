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

package io.github.eb4j.mdict;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/**
 * 词条索引的磁盘缓存。
 * <p>
 * 首次解析后把 key blob、二分所需的偏移表以及记录 offset 顺序写入
 * {@code <cacheDir>/<源文件名>.idx}，下次启动直接读回，跳过整词库 key block 的解压与解码。
 * 源文件大小或修改时间变化时缓存自动失效。
 * <p>
 * 读写都用 ByteBuffer 批量操作：逐元素 DataInputStream 在 ART 解释执行下会成为冷启动瓶颈。
 */
final class DictionaryIndexCache {

    private static final int MAGIC = 0x4D444943; // "MDIC"
    /** 索引结构或 key 排序逻辑变化时递增，旧缓存自动失效。 */
    private static final int VERSION = 5;
    private static final int FLAG_DATA_OFFSETS = 1;
    /** magic、version、源文件大小、修改时间、key 数、blob 长度、记录数、标志位。 */
    private static final int HEADER_SIZE = 4 + 4 + 8 + 8 + 4 + 4 + 4 + 4;
    /** 防御损坏缓存导致超大数组分配。 */
    private static final int MAX_ENTRIES = 50_000_000;

    private DictionaryIndexCache() {
    }

    /** 读出的索引；MDD 额外带一份升序资源 offset。 */
    static final class Entry {
        final DictionaryData data;
        final long[] dataOffsets;

        Entry(final DictionaryData data, final long[] dataOffsets) {
            this.data = data;
            this.dataOffsets = dataOffsets;
        }
    }

    static File fileFor(final File cacheDir, final File source) {
        return fileFor(cacheDir, source.getName());
    }

    static File fileFor(final File cacheDir, final String sourceName) {
        String name = sourceName.replaceAll("[\\\\/:*?\"<>|]", "_");
        return new File(cacheDir, name + ".idx");
    }

    /**
     * 读取并校验缓存；不存在、损坏或与源文件不匹配时返回 null。
     */
    static Entry read(final File source, final File cacheDir) {
        return read(source.getName(), source.length(), source.lastModified(), cacheDir);
    }

    /**
     * 按来源名称、大小与修改时间校验缓存；外部文件（content://）没有 File 对象时使用。
     */
    static Entry read(final String sourceName, final long sourceLength, final long sourceLastModified,
                      final File cacheDir) {
        File cache = fileFor(cacheDir, sourceName);
        if (!cache.isFile()) {
            return null;
        }
        long length = cache.length();
        if (length < HEADER_SIZE || length > Integer.MAX_VALUE) {
            return null;
        }
        try (FileInputStream stream = new FileInputStream(cache)) {
            ByteBuffer buffer = stream.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, length);
            if (buffer.getInt() != MAGIC || buffer.getInt() != VERSION) {
                return null;
            }
            if (buffer.getLong() != sourceLength || buffer.getLong() != sourceLastModified) {
                return null;
            }
            int count = buffer.getInt();
            int blobLength = buffer.getInt();
            int valueTotal = buffer.getInt();
            int flags = buffer.getInt();
            boolean hasOffsets = (flags & FLAG_DATA_OFFSETS) != 0;
            long expected = HEADER_SIZE + (long) blobLength + 8L * (count + 1) + 8L * valueTotal
                    + (hasOffsets ? 8L * valueTotal : 0);
            if (count < 0 || count > MAX_ENTRIES || blobLength < 0 || valueTotal < 0 || count > valueTotal
                    || expected != length) {
                return null;
            }
            byte[] blob = new byte[blobLength];
            buffer.get(blob);
            int[] keyStarts = new int[count + 1];
            buffer.asIntBuffer().get(keyStarts);
            buffer.position(buffer.position() + 4 * (count + 1));
            int[] valueStarts = new int[count + 1];
            buffer.asIntBuffer().get(valueStarts);
            buffer.position(buffer.position() + 4 * (count + 1));
            long[] values = new long[valueTotal];
            buffer.asLongBuffer().get(values);
            buffer.position(buffer.position() + 8 * valueTotal);
            if (keyStarts[count] != blobLength || valueStarts[count] != valueTotal) {
                return null;
            }
            long[] offsets = null;
            if (hasOffsets) {
                offsets = new long[valueTotal];
                buffer.asLongBuffer().get(offsets);
            }
            return new Entry(new DictionaryData(blob, keyStarts, valueStarts, values, count), offsets);
        } catch (IOException | RuntimeException e) {
            // 缓存损坏时静默回退到重新解析
            return null;
        }
    }

    /**
     * 写入缓存；失败时静默忽略，不影响正常查询。
     *
     * @param dataOffsets MDD 的全部记录起始 offset（升序）；MDX 传 null
     */
    static void write(final File source, final File cacheDir, final DictionaryData data,
                      final long[] dataOffsets) {
        write(source.getName(), source.length(), source.lastModified(), cacheDir, data, dataOffsets);
    }

    /**
     * 写入缓存；失败时静默忽略，不影响正常查询。
     *
     * @param dataOffsets MDD 的全部记录起始 offset（升序）；MDX 传 null
     */
    static void write(final String sourceName, final long sourceLength, final long sourceLastModified,
                      final File cacheDir, final DictionaryData data, final long[] dataOffsets) {
        if (!cacheDir.isDirectory() && !cacheDir.mkdirs()) {
            return;
        }
        int count = data.size();
        byte[] blob = data.getKeyBlob();
        int[] keyStarts = data.getKeyStarts();
        int[] valueStarts = data.getValueStarts();
        long[] values = data.getValues();
        boolean hasOffsets = dataOffsets != null;
        long size = HEADER_SIZE + (long) blob.length + 8L * (count + 1) + 8L * values.length
                + (hasOffsets ? 8L * dataOffsets.length : 0);
        if (size > Integer.MAX_VALUE) {
            return;
        }
        File cache = fileFor(cacheDir, sourceName);
        File temp = new File(cacheDir, cache.getName() + ".tmp");
        ByteBuffer buffer = ByteBuffer.allocate((int) size);
        buffer.putInt(MAGIC);
        buffer.putInt(VERSION);
        buffer.putLong(sourceLength);
        buffer.putLong(sourceLastModified);
        buffer.putInt(count);
        buffer.putInt(blob.length);
        buffer.putInt(values.length);
        buffer.putInt(hasOffsets ? FLAG_DATA_OFFSETS : 0);
        buffer.put(blob);
        buffer.asIntBuffer().put(keyStarts);
        buffer.position(buffer.position() + 4 * (count + 1));
        buffer.asIntBuffer().put(valueStarts);
        buffer.position(buffer.position() + 4 * (count + 1));
        buffer.asLongBuffer().put(values);
        buffer.position(buffer.position() + 8 * values.length);
        if (hasOffsets) {
            buffer.asLongBuffer().put(dataOffsets);
            buffer.position(buffer.position() + 8 * dataOffsets.length);
        }
        buffer.flip();
        try (FileOutputStream out = new FileOutputStream(temp)) {
            FileChannel channel = out.getChannel();
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
        } catch (IOException | RuntimeException e) {
            runCatchingDelete(temp);
            return;
        }
        if (!temp.renameTo(cache)) {
            runCatchingDelete(cache);
            if (!temp.renameTo(cache)) {
                runCatchingDelete(temp);
            }
        }
    }

    private static void runCatchingDelete(final File file) {
        try {
            if (file.exists() && !file.delete()) {
                file.deleteOnExit();
            }
        } catch (RuntimeException ignore) {
            // ignore
        }
    }
}
