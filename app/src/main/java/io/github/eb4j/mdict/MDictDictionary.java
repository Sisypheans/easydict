/*
 * MD4J, a parser library for MDict format.
 * Copyright (C) 2021,2022 Hiroshi Miura.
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

import io.github.eb4j.mdict.io.MDFileInputStream;
import io.github.eb4j.mdict.io.MDictUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DataFormatException;

public class MDictDictionary {
    private final MDFileInputStream mdInputStream;
    private final DictionaryData dictionaryData;
    private final RecordIndex recordIndex;
    /** MDD 所有资源的起始 offset（升序），用于判断单条资源的结束位置；MDX 为 null。 */
    private final long[] dataOffsets;
    private final Map<Long, String> textCache = new LinkedHashMap<Long, String>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<Long, String> eldest) {
            return size() > 512;
        }
    };

    /** 解压后的 record block 缓存，避免同一块内多条记录反复解压。 */
    private final Map<Integer, byte[]> blockCache = new LinkedHashMap<Integer, byte[]>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<Integer, byte[]> eldest) {
            return size() > 12;
        }
    };

    private final Object blockLock = new Object();

    private final String mdxVersion;
    private final String title;
    private final Charset encoding;
    private final String creationDate;
    private final String format;
    private final String description;
    private final String styleSheet;
    private final String encrypted;
    private final String keyCaseSensitive;
    private final boolean mdx;

    public MDictDictionary(final MDictDictionaryInfo info, final DictionaryData index,
                           final RecordIndex recordIndex, final MDFileInputStream mdInputStream,
                           final boolean mdx, final long[] dataOffsets) {
        dictionaryData = index;
        this.recordIndex = recordIndex;
        this.mdInputStream = mdInputStream;
        this.dataOffsets = dataOffsets;
        //
        mdxVersion = info.getRequiredEngineVersion();
        title = info.getTitle();
        String encodingName = info.getEncoding();
        if (encodingName == null || encodingName.isEmpty()) {
            encodingName = "UTF-8";
        }
        if (encodingName.equalsIgnoreCase("UTF-16")) {
            encodingName = "UTF-16LE";
        }
        encoding = Charset.forName(encodingName);
        creationDate = info.getCreationDate();
        format = info.getFormat();
        description = info.getDescription();
        styleSheet = info.getStyleSheet();
        encrypted = info.getEncrypted();
        keyCaseSensitive = info.getKeyCaseSensitive();
        this.mdx = mdx;
    }

    public String getMdxVersion() {
        return mdxVersion;
    }

    public Charset getEncoding() {
        return encoding;
    }

    public String getTitle() {
        return title;
    }

    public String getCreationDate() {
        return creationDate;
    }

    public String getFormat() {
        return format;
    }

    public String getDescription() {
        return description;
    }

    public boolean isHeaderEncrypted() {
        if ("No".equalsIgnoreCase(encrypted)) {
            return false;
        }
        if ("Yes".equalsIgnoreCase(encrypted)) {
            return true;
        }
        try {
            return (Integer.parseInt(encrypted) & 0x01) > 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public boolean isIndexEncrypted() {
        if ("Yes".equals(encrypted)) {
            return true;
        }
        if ("No".equals(encrypted)) {
            return false;
        }
        return (Integer.parseInt(encrypted) & 0x02) > 0;
    }

    public boolean isMdx() {
        return mdx;
    }

    /** 词条/资源数量。 */
    public int getEntryCount() {
        return dictionaryData.size();
    }

    public boolean isKeyCaseSensitive() {
        return "Yes".equals(keyCaseSensitive) || "true".equals(keyCaseSensitive);
    }

    public String getStyleSheet() {
        return styleSheet;
    }

    public List<Map.Entry<String, String>> readArticlesPredictive(final String word) throws MDException {
        if (!mdx) {
            throw new MDException("Can not retrieve text data from MDD file.");
        }
        List<Map.Entry<String, String>> result = new ArrayList<>();
        for (Map.Entry<String, Long> entry : getEntriesPredictive(word)) {
            addEntry(result, entry);
        }
        return result;
    }

    public List<Map.Entry<String, String>> readArticles(final String word) throws MDException {
        if (!mdx) {
            throw new MDException("Can not retrieve text data from MDD file.");
        }
        List<Map.Entry<String, String>> result = new ArrayList<>();
        for (Map.Entry<String, Long> entry : getEntries(word)) {
            addEntry(result, entry);
        }
        return result;
    }

    /**
     * 读取 MDD 中的资源数据（图片、发音等）。
     * 路径容错：忽略开头斜杠/反斜杠的差异，并在找不到时尝试小写形式。
     */
    public byte[] readData(final String path) throws MDException {
        for (String candidate : resourceCandidates(path)) {
            for (Map.Entry<String, Long> entry : getEntries(candidate)) {
                if (entry.getKey().equals(candidate)) {
                    return getData(entry.getValue());
                }
            }
        }
        return null;
    }

    private static List<String> resourceCandidates(final String path) {
        List<String> list = new ArrayList<>();
        String clean = path;
        int cut = clean.indexOf('?');
        if (cut >= 0) {
            clean = clean.substring(0, cut);
        }
        cut = clean.indexOf('#');
        if (cut >= 0) {
            clean = clean.substring(0, cut);
        }
        clean = clean.replace('\\', '/');
        String body = clean.startsWith("/") ? clean.substring(1) : clean;
        addCandidate(list, clean);
        addCandidate(list, body);
        addCandidate(list, "/" + body);
        int initial = list.size();
        for (int i = 0; i < initial; i++) {
            addCandidate(list, list.get(i).toLowerCase());
        }
        return list;
    }

    private static void addCandidate(final List<String> list, final String value) {
        if (!value.isEmpty() && !list.contains(value)) {
            list.add(value);
        }
    }

    public List<Map.Entry<String, Long>> getEntries(final String word) {
        return dictionaryData.lookUp(word);
    }

    /** 词典中的唯一键数量（相同键的多条记录只算一次）。 */
    public int keyCount() {
        return dictionaryData.size();
    }

    public String keyAt(final int index) {
        return dictionaryData.keyAt(index);
    }

    public List<Map.Entry<String, Long>> getEntriesPredictive(final String word) {
        return dictionaryData.lookUpPredictive(word);
    }

    public List<Map.Entry<String, Long>> getEntriesPredictive(final String word, final int limit) {
        return dictionaryData.lookUpPredictive(word, limit);
    }

    public byte[] getData(final Long offset) throws MDException {
        int index = recordIndex.searchOffsetIndex(offset);
        long blockStart = recordIndex.getRecordOffsetDecomp(index);
        byte[] block = getBlock(index);
        long end = blockStart + block.length;
        if (dataOffsets != null) {
            int next = upperBound(dataOffsets, offset);
            if (next < dataOffsets.length) {
                end = Math.min(end, dataOffsets[next]);
            }
        }
        int start = (int) (offset - blockStart);
        int dataSize = (int) (end - offset);
        if (start < 0 || dataSize <= 0 || start + dataSize > block.length) {
            throw new MDException("Invalid record size.");
        }
        byte[] result = new byte[dataSize];
        System.arraycopy(block, start, result, 0, dataSize);
        return result;
    }

    /** 取解压后的完整 record block，带 LRU 缓存。 */
    private byte[] getBlock(final int index) throws MDException {
        synchronized (blockLock) {
            byte[] cached = blockCache.get(index);
            if (cached != null) {
                return cached;
            }
            try {
                mdInputStream.seek(recordIndex.getCompOffset(index));
                byte[] buf = MDictUtils.decompressBuf(
                    mdInputStream,
                    recordIndex.getRecordCompSize(index),
                    recordIndex.getRecordDecompSize(index),
                    false
                );
                blockCache.put(index, buf);
                return buf;
            } catch (IOException e) {
                throw new MDException("IO error.", e);
            } catch (DataFormatException e) {
                throw new MDException("Decompressed data seems incorrect.", e);
            }
        }
    }

    public String getText(final Long offset) throws MDException {
        if (!mdx) {
            throw new MDException("Can not retrieve text data from MDD file.");
        }
        int index = recordIndex.searchOffsetIndex(offset);
        int start = (int) (offset - recordIndex.getRecordOffsetDecomp(index));
        byte[] block = getBlock(index);
        if (start < 0 || start >= block.length) {
            throw new MDException("Invalid record offset.");
        }
        return readRecord(block, start);
    }

    /** 返回第一个大于 value 的下标。 */
    private static int upperBound(final long[] array, final long value) {
        int low = 0;
        int high = array.length;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (array[middle] <= value) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    private String readRecord(final byte[] block, final int start) {
        int end = start;
        if (StandardCharsets.UTF_16LE.equals(encoding) || StandardCharsets.UTF_16.equals(encoding)) {
            while (end + 1 < block.length) {
                if (block[end] == 0 && block[end + 1] == 0) {
                    break;
                }
                end += 2;
            }
        } else {
            while (end < block.length && block[end] != 0) {
                end++;
            }
        }
        return new String(block, start, Math.max(0, end - start), encoding);
    }

    private void addEntry(final List<Map.Entry<String, String>> result, final Map.Entry<String, Long> entry)
            throws MDException {
        result.add(new AbstractMap.SimpleEntry<>(entry.getKey(), getCachedText(entry.getValue())));
    }

    private String getCachedText(final long offset) throws MDException {
        synchronized (textCache) {
            String cached = textCache.get(offset);
            if (cached != null) {
                return cached;
            }
        }
        String text = getText(offset);
        synchronized (textCache) {
            textCache.put(offset, text);
        }
        return text;
    }

    private static String getBaseName(final String path) {
        String f = path;
        if (f.endsWith(".mdx")) {
            f = f.substring(0, f.length() - ".mdx".length());
        }
        return f;
    }

    public static MDictDictionary loadDictionary(final String mdxFile) throws MDException {
        return loadDictionary(mdxFile, null);
    }

    /**
     * 加载 MDX 词库；提供 cacheDir 时优先读取已落盘的索引缓存。
     *
     * @param mdxFile 词库文件路径
     * @param cacheDir 索引缓存目录，null 表示不使用缓存
     */
    public static MDictDictionary loadDictionary(final String mdxFile, final File cacheDir) throws MDException {
        File file = new File(mdxFile);
        if (!file.isFile()) {
            throw new MDException("Target file is not MDict file.");
        }
        byte[] keyword = loadDictionaryKey(mdxFile);
        try {
            MDFileInputStream mdxInputStream = new MDFileInputStream(mdxFile);
            return loadDictionary(mdxInputStream, keyword, file.getName(),
                    file.length(), file.lastModified(), cacheDir);
        } catch (IOException | DataFormatException e) {
            throw new MDException("Dictionary data read error", e);
        }
    }

    /**
     * 从外部文件描述符加载 MDX 词库，避免把词库复制到应用目录。
     *
     * @param fd 文件描述符，调用方负责在其生命周期内保持有效
     * @param fileLength 源文件长度，用于索引缓存校验
     * @param fileModified 源文件修改时间，用于索引缓存校验
     * @param sourceName 源文件名，用于命名索引缓存
     * @param cacheDir 索引缓存目录，null 表示不使用缓存
     */
    public static MDictDictionary loadDictionary(final FileDescriptor fd, final long fileLength,
                                                 final long fileModified, final String sourceName,
                                                 final File cacheDir) throws MDException {
        try {
            return loadDictionary(new MDFileInputStream(fd), null, sourceName,
                    fileLength, fileModified, cacheDir);
        } catch (IOException | DataFormatException e) {
            throw new MDException("Dictionary data read error", e);
        }
    }

    private static MDictDictionary loadDictionary(final MDFileInputStream mdxInputStream,
                                                  final byte[] keyword, final String sourceName,
                                                  final long fileLength, final long fileModified,
                                                  final File cacheDir)
            throws IOException, DataFormatException, MDException {
        MDictParser parser = MDictParser.createMDXParser(mdxInputStream);
        MDictDictionaryInfo info = parser.parseHeader();
        DictionaryIndexCache.Entry cached = cacheDir == null ? null
                : DictionaryIndexCache.read(sourceName, fileLength, fileModified, cacheDir);
        if (cached != null && !parser.isHeaderEncrypted()) {
            parser.useIndex(cached.data);
        } else {
            cached = null;
        }
        DictionaryData index = parser.parseIndex(keyword);
        RecordIndex record = parser.parseRecordBlock();
        if (cached == null && cacheDir != null) {
            DictionaryIndexCache.write(sourceName, fileLength, fileModified, cacheDir, index, null);
        }
        return new MDictDictionary(info, index, record, mdxInputStream, true, null);
    }

    /**
     * 加载与 mdx 同名的 MDD 资源库（mdict4j 原有约定）。
     */
    public static MDictDictionary loadDictionaryData(final String mdxFile) throws MDException, IOException {
        return loadMdd(getBaseName(mdxFile) + ".mdd");
    }

    /**
     * 加载任意路径的 MDD 资源库。与 mdict4j 的 loadDictionaryData 不同，
     * 这里不要求与 mdx 同名，方便应用自行管理资源文件。
     *
     * @param mddFile MDD 文件路径
     * @return 只读资源词典
     * @throws MDException 文件损坏或格式不支持时抛出
     */
    public static MDictDictionary loadMdd(final String mddFile) throws MDException {
        return loadMdd(mddFile, null);
    }

    /**
     * 加载 MDD 资源库；提供 cacheDir 时优先读取已落盘的索引缓存。
     */
    public static MDictDictionary loadMdd(final String mddFile, final File cacheDir) throws MDException {
        File file = new File(mddFile);
        if (!file.isFile()) {
            throw new MDException("Target file is not MDD file.");
        }
        try {
            return loadMdd(new MDFileInputStream(mddFile), file.getName(),
                    file.length(), file.lastModified(), cacheDir);
        } catch (IOException | DataFormatException e) {
            throw new MDException("MDD data read error", e);
        }
    }

    /**
     * 从外部文件描述符加载 MDD 资源库，避免把资源库复制到应用目录。
     *
     * @param fd 文件描述符，调用方负责在其生命周期内保持有效
     * @param fileLength 源文件长度，用于索引缓存校验
     * @param fileModified 源文件修改时间，用于索引缓存校验
     * @param sourceName 源文件名，用于命名索引缓存
     * @param cacheDir 索引缓存目录，null 表示不使用缓存
     */
    public static MDictDictionary loadMdd(final FileDescriptor fd, final long fileLength,
                                          final long fileModified, final String sourceName,
                                          final File cacheDir) throws MDException {
        try {
            return loadMdd(new MDFileInputStream(fd), sourceName, fileLength, fileModified, cacheDir);
        } catch (IOException | DataFormatException e) {
            throw new MDException("MDD data read error", e);
        }
    }

    private static MDictDictionary loadMdd(final MDFileInputStream stream, final String sourceName,
                                           final long fileLength, final long fileModified,
                                           final File cacheDir)
            throws IOException, DataFormatException, MDException {
        MDictParser parser = MDictParser.createMDDParser(stream);
        MDictDictionaryInfo info = parser.parseHeader();
        // MDD 的 key 固定为 UTF-16LE
        info.setEncoding("UTF-16LE");
        DictionaryIndexCache.Entry cached = cacheDir == null ? null
                : DictionaryIndexCache.read(sourceName, fileLength, fileModified, cacheDir);
        if (cached != null) {
            parser.useIndex(cached.data);
        }
        DictionaryData index = parser.parseIndex(null);
        RecordIndex record = parser.parseRecordBlock();
        long[] offsets = cached == null ? parser.getDataOffsets() : cached.dataOffsets;
        if (offsets == null) {
            // 旧缓存或解析失败时兜底：从索引里的记录 offset 还原
            offsets = index.sortedValues();
        }
        if (cached == null && cacheDir != null) {
            DictionaryIndexCache.write(sourceName, fileLength, fileModified, cacheDir, index, offsets);
        }
        return new MDictDictionary(info, index, record, stream, false, offsets);
    }

    /**
     * parse dictionary.key file and return 128-bit regcode.
     * @param mdxFile dictionary file path.
     * @return byte[] password data, or null when error occurred
     */
    private static byte[] loadDictionaryKey(final String mdxFile) {
        String dictName = getBaseName(mdxFile);
        File keyFile = new File(dictName + ".key");
        if (!keyFile.isFile() || !keyFile.canRead()) {
            return null;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(keyFile), StandardCharsets.UTF_8))) {
            String first = reader.readLine();
            if (first != null && first.length() >= 32) {
                byte[] keydata = new byte[16];
                for (int i = 0; i < 16; i++) {
                    int high = Character.digit(first.charAt(i * 2), 16);
                    int low = Character.digit(first.charAt(i * 2 + 1), 16);
                    if (high < 0 || low < 0) {
                        return null;
                    }
                    keydata[i] = (byte) ((high << 4) | low);
                }
                return keydata;
            }
        } catch (IOException ignore) {
            // ignore
        }
        return null;
    }
}
