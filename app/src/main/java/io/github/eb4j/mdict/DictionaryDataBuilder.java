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

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 顺序收集 key/value，最后整理成「UTF-8 blob + 偏移表」。
 * 源文件里的 key 不保证按字节序排列，构建时统一排序并按最终顺序重排 blob。
 */
public final class DictionaryDataBuilder {

    private byte[] blob = new byte[1 << 12];
    private int blobLength;
    /** starts[i] 为第 i 个 key 的起点；build 时补上结束位置。 */
    private int[] starts = new int[1 << 6];
    private long[] values = new long[1 << 6];
    private int count;

    public DictionaryDataBuilder() {
    }

    /**
     * 插入一个 key=value。value 是记录在文件中的 offset。
     */
    public void add(final String key, final long value) {
        byte[] bytes = key.getBytes(StandardCharsets.UTF_8);
        ensureStarts(count + 2);
        ensureValues(count + 1);
        starts[count] = blobLength;
        if (blobLength + bytes.length > blob.length) {
            int capacity = blob.length;
            while (capacity < blobLength + bytes.length) {
                capacity <<= 1;
            }
            blob = Arrays.copyOf(blob, capacity);
        }
        System.arraycopy(bytes, 0, blob, blobLength, bytes.length);
        blobLength += bytes.length;
        values[count] = value;
        count++;
    }

    public DictionaryData build() {
        ensureStarts(count + 1);
        starts[count] = blobLength;
        int[] order = sortedOrder();

        // 原词库 key 顺序不一定是字节序（很多 MDX 按大小写不敏感排序），
        // 必须先按最终顺序重排 key blob，否则 keyStarts 会失去单调性，
        // 导致二分查找和前缀联想命中错误的 key 区间（词条内容会串到一起）。
        byte[] keyBlob = new byte[blobLength];
        int[] keyStarts = new int[count + 1];
        long[] keyValues = new long[count];
        int position = 0;
        for (int i = 0; i < count; i++) {
            int source = order[i];
            int start = starts[source];
            int end = starts[source + 1];
            keyStarts[i] = position;
            System.arraycopy(blob, start, keyBlob, position, end - start);
            position += end - start;
            keyValues[i] = values[source];
        }
        keyStarts[count] = position;

        int[] finalKeyStarts = new int[count + 1];
        int[] finalValueStarts = new int[count + 1];
        long[] finalValues = new long[count];
        // 合并重复 key 时必须同时压缩 key blob。旧实现只减少了逻辑 key 数量，
        // 却保留每个原始 key 的起止偏移，导致 keyAt 读出「ああああ」这类拼接词，
        // 二分精确查询也会漏掉它。
        byte[] compactBlob = new byte[blobLength];
        int compactPosition = 0;
        int keyCount = 0;
        int valueCount = 0;
        int i = 0;
        while (i < count) {
            int start = keyStarts[i];
            int end = keyStarts[i + 1];
            finalKeyStarts[keyCount] = compactPosition;
            System.arraycopy(keyBlob, start, compactBlob, compactPosition, end - start);
            compactPosition += end - start;
            finalValueStarts[keyCount] = valueCount;
            finalValues[valueCount++] = keyValues[i];
            i++;
            // 同一 key 的多条记录合并到相邻位置
            while (i < count && sameKey(keyBlob, start, end, keyStarts[i], keyStarts[i + 1])) {
                finalValues[valueCount++] = keyValues[i];
                i++;
            }
            keyCount++;
        }
        finalKeyStarts[keyCount] = compactPosition;
        finalValueStarts[keyCount] = valueCount;
        return new DictionaryData(
                Arrays.copyOf(compactBlob, compactPosition),
                Arrays.copyOf(finalKeyStarts, keyCount + 1),
                Arrays.copyOf(finalValueStarts, keyCount + 1),
                Arrays.copyOf(finalValues, valueCount),
                keyCount);
    }

    /** 按无符号字节序生成下标排序。 */
    private int[] sortedOrder() {
        Integer[] boxed = new Integer[count];
        for (int i = 0; i < count; i++) {
            boxed[i] = i;
        }
        Arrays.sort(boxed, (a, b) -> compare(starts[a], starts[a + 1], starts[b], starts[b + 1]));
        int[] order = new int[count];
        for (int i = 0; i < count; i++) {
            order[i] = boxed[i];
        }
        return order;
    }

    private int compare(final int aStart, final int aEnd, final int bStart, final int bEnd) {
        int length = Math.min(aEnd - aStart, bEnd - bStart);
        for (int i = 0; i < length; i++) {
            int a = blob[aStart + i] & 0xff;
            int b = blob[bStart + i] & 0xff;
            if (a != b) {
                return a - b;
            }
        }
        return (aEnd - aStart) - (bEnd - bStart);
    }

    private boolean sameKey(final byte[] data, final int aStart, final int aEnd,
                            final int bStart, final int bEnd) {
        if (aEnd - aStart != bEnd - bStart) {
            return false;
        }
        for (int i = 0; i < aEnd - aStart; i++) {
            if (data[aStart + i] != data[bStart + i]) {
                return false;
            }
        }
        return true;
    }

    private void ensureStarts(final int size) {
        if (size > starts.length) {
            starts = Arrays.copyOf(starts, Math.max(size, starts.length * 2));
        }
    }

    private void ensureValues(final int size) {
        if (size > values.length) {
            values = Arrays.copyOf(values, Math.max(size, values.length * 2));
        }
    }
}
