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

import java.util.Arrays;

/**
 * POJO of record index.
 */
public final class RecordIndex {
    private final long[] recordCompSize;
    private final long[] recordDecompSize;
    private final long[] recordOffsetComp;
    private final long[] recordOffsetDecomp;
    private final long recordNumEntries;

    public RecordIndex(final long[] recordCompSize, final long[] recordDecompSize, final long[] recordOffsetComp,
                       final long[] recordOffsetDecomp, final long recordNumEntries) {
        this.recordCompSize = Arrays.copyOf(recordCompSize, recordCompSize.length);
        this.recordDecompSize = Arrays.copyOf(recordDecompSize, recordDecompSize.length);
        this.recordOffsetComp = Arrays.copyOf(recordOffsetComp, recordOffsetComp.length);
        this.recordOffsetDecomp = Arrays.copyOf(recordOffsetDecomp, recordOffsetDecomp.length);
        this.recordNumEntries = recordNumEntries;
    }

    public long getRecordCompSize(final int index) {
        return recordCompSize[index];
    }

    public long getRecordDecompSize(final int index) {
        return recordDecompSize[index];
    }

    public long getRecordOffsetDecomp(final int index) {
        return recordOffsetDecomp[index];
    }

    public long getCompOffset(final int index) {
        return recordOffsetComp[index];
    }

    public long getRecordNumEntries() {
        return recordNumEntries;
    }

    /**
     * 二分查找 offset 所在的 record block。
     *
     * 上游实现（mdict4j 0.4.0）在 offset 落在块边界或存在空块时会死循环，
     * 这里改为标准写法并处理空块。
     */
    public int searchOffsetIndex(final long off) throws MDException {
        int last = recordOffsetDecomp.length - 2;
        if (last < 0 || off < 0 || off > recordOffsetDecomp[last + 1]) {
            throw new MDException("Wrong search index!!");
        }
        int low = 0;
        int high = last;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            long begin = recordOffsetDecomp[middle];
            long end = recordOffsetDecomp[middle + 1];
            if (off < begin) {
                high = middle - 1;
            } else if (off >= end) {
                low = middle + 1;
            } else {
                return middle;
            }
        }
        // 空块会产生重复的 offset，退化为线性查找
        for (int i = Math.max(0, low - 1); i <= Math.min(last, low + 1); i++) {
            if (recordOffsetDecomp[i] <= off && off < recordOffsetDecomp[i + 1]) {
                return i;
            }
        }
        throw new MDException("Wrong search index!!");
    }

}
