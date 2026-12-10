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
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map.Entry;

/**
 * 基于有序 key 数组的词条存储。
 * <p>
 * key 以 UTF-8 字节一次连续存放（blob + 偏移表），查询时按无符号字节序二分，
 * 只把命中的 key 解码成 String。相比 String[]，冷启动时省掉了逐 key 建对象与 GC，
 * 也让「索引落盘后直接读回」成为可能。
 */
public final class DictionaryData {

    private final byte[] keyBlob;
    /** keyStarts[i] 为第 i 个 key 在 blob 中的起点，长度 size()+1。 */
    private final int[] keyStarts;
    /** valueStarts[i] 为第 i 个 key 的记录在 values 中的起点，长度 size()+1。 */
    private final int[] valueStarts;
    /** 所有记录 offset 顺序存放；同一 key 的多条记录相邻。 */
    private final long[] values;
    private final int count;

    DictionaryData(final byte[] keyBlob, final int[] keyStarts, final int[] valueStarts,
                   final long[] values, final int count) {
        this.keyBlob = keyBlob;
        this.keyStarts = keyStarts;
        this.valueStarts = valueStarts;
        this.values = values;
        this.count = count;
    }

    /**
     * 精确查询。
     */
    public List<Entry<String, Long>> lookUp(final String word) {
        List<Entry<String, Long>> result = new ArrayList<>();
        int index = indexOf(word.getBytes(StandardCharsets.UTF_8));
        if (index >= 0) {
            get(index, result);
        }
        return result;
    }

    /**
     * 前缀联想。
     */
    public List<Entry<String, Long>> lookUpPredictive(final String word) {
        return predictive(word, Integer.MAX_VALUE);
    }

    /**
     * 带数量上限的前缀联想：只取前 limit 条，避免短前缀物化上万个词条。
     */
    public List<Entry<String, Long>> lookUpPredictive(final String word, final int limit) {
        return predictive(word, limit);
    }

    private List<Entry<String, Long>> predictive(final String prefix, final int limit) {
        List<Entry<String, Long>> result = new ArrayList<>();
        if (limit <= 0) {
            return result;
        }
        byte[] bytes = prefix.getBytes(StandardCharsets.UTF_8);
        int index = lowerBound(bytes);
        while (index < count && startsWith(index, bytes)) {
            get(index, result);
            if (result.size() >= limit) {
                break;
            }
            index++;
        }
        if (result.size() > limit) {
            return new ArrayList<>(result.subList(0, limit));
        }
        return result;
    }

    /** 二分查找精确匹配，返回下标或 -1。 */
    private int indexOf(final byte[] word) {
        int low = 0;
        int high = count - 1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            int compare = compareKey(middle, word);
            if (compare < 0) {
                low = middle + 1;
            } else if (compare > 0) {
                high = middle - 1;
            } else {
                return middle;
            }
        }
        return -1;
    }

    /** 返回第一个不小于 prefix 的下标。 */
    private int lowerBound(final byte[] prefix) {
        int low = 0;
        int high = count;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (compareKey(middle, prefix) < 0) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    /** 按无符号字节序比较第 index 个 key 与给定字节。 */
    private int compareKey(final int index, final byte[] other) {
        int start = keyStarts[index];
        int end = keyStarts[index + 1];
        int length = Math.min(end - start, other.length);
        for (int i = 0; i < length; i++) {
            int a = keyBlob[start + i] & 0xff;
            int b = other[i] & 0xff;
            if (a != b) {
                return a - b;
            }
        }
        return (end - start) - other.length;
    }

    private boolean startsWith(final int index, final byte[] prefix) {
        int start = keyStarts[index];
        int end = keyStarts[index + 1];
        if (end - start < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (keyBlob[start + i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    /** 按键下标读取完整词条键；用于校验索引顺序与诊断。 */
    public String keyAt(final int index) {
        if (index < 0 || index >= count) {
            throw new IndexOutOfBoundsException(index);
        }
        int start = keyStarts[index];
        return new String(keyBlob, start, keyStarts[index + 1] - start, StandardCharsets.UTF_8);
    }

    /**
     * 把一个 key 的多条记录展开成 entry 列表。
     */
    private void get(final int index, final List<Entry<String, Long>> into) {
        int start = keyStarts[index];
        String key = new String(keyBlob, start, keyStarts[index + 1] - start, StandardCharsets.UTF_8);
        for (int i = valueStarts[index]; i < valueStarts[index + 1]; i++) {
            into.add(new AbstractMap.SimpleImmutableEntry<>(key, values[i]));
        }
    }

    /**
     * 所有记录 offset 的升序副本；MDD 用它判断每条资源的结束位置。
     */
    public long[] sortedValues() {
        long[] copy = values.clone();
        java.util.Arrays.sort(copy);
        return copy;
    }

    /**
     * 词条数量。
     */
    public int size() {
        return count;
    }

    byte[] getKeyBlob() {
        return keyBlob;
    }

    int[] getKeyStarts() {
        return keyStarts;
    }

    int[] getValueStarts() {
        return valueStarts;
    }

    long[] getValues() {
        return values;
    }
}
