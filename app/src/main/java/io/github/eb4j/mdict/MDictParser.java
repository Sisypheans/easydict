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

import io.github.eb4j.mdict.io.MDBlockInputStream;
import io.github.eb4j.mdict.io.MDFileInputStream;
import io.github.eb4j.mdict.io.MDInputStream;
import io.github.eb4j.mdict.io.MDictUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Adler32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

abstract class MDictParser {

    protected final MDFileInputStream mdInputStream;
    protected MDictDictionaryInfo dictionaryInfo;

    protected long keyNumBlocks;
    protected long keySum;
    protected long keyIndexDecompLen = 0;  // used only when v2
    protected long keyIndexCompLen;
    protected long keyBlocksLen;

    protected int[] numEntries;

    /** 仅 MDD：所有资源数据的起始 offset（升序），用于计算单条资源的真实长度。 */
    protected long[] dataOffsets;

    /** 缓存命中的索引；非空时跳过 key block 解压，只把文件指针移到 record block。 */
    private DictionaryData cachedIndex;

    protected final List<String> firstKeys = new ArrayList<>();
    protected final List<String> lastKeys = new ArrayList<>();

    private static final Pattern MDD_REPLACE_PATTERN = Pattern.compile(Pattern.quote("\\"));


    MDictParser(final MDFileInputStream mdInputStream) {
        this.mdInputStream = mdInputStream;
    }

    protected static MDictParser createMDXParser(final MDFileInputStream inputStream) {
        return new MDictParser(inputStream) {
            @Override
            protected boolean isV2Index() {
                String requiredVersion = dictionaryInfo.getRequiredEngineVersion();
                return !requiredVersion.startsWith("1");
            }
        };
    }

    protected static MDictParser createMDDParser(final MDFileInputStream inputStream) {
        return new MDictParser(inputStream) {
            @Override
            protected boolean isV2Index() {
                return true;
            }
            @Override
            protected String unescapeKey(final String keytext) {
                return MDD_REPLACE_PATTERN.matcher(keytext).replaceAll("/");
            }
            @Override
            protected boolean isMdd() {
                return true;
            }
        };
    }

    Charset getDictCharset() {
        String encoding = dictionaryInfo.getEncoding();
        if (encoding == null || encoding.equals("")) {
            return StandardCharsets.UTF_8;
        }
        if (encoding.equalsIgnoreCase("UTF-8")) {
            return StandardCharsets.UTF_8;
        }
        if (encoding.equalsIgnoreCase("UTF-16") || encoding.equalsIgnoreCase("UTF-16LE")) {
            return StandardCharsets.UTF_16LE;
        }
        if (encoding.equalsIgnoreCase("ISO-8859-1")) {
            return StandardCharsets.ISO_8859_1;
        }
        if (encoding.equalsIgnoreCase("GBK") || encoding.equalsIgnoreCase("GB2312")) {
            return Charset.forName("GB18030");
        }
        // fall back to UTF-8
        return StandardCharsets.UTF_8;
    }

    protected abstract boolean isV2Index();

    protected boolean isHeaderEncrypted() {
        if (!isV2Index()) {
            return false;
        }
        String encrypted = dictionaryInfo.getEncrypted();
        if (encrypted == null || encrypted.isEmpty() || "No".equalsIgnoreCase(encrypted)) {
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

    boolean isIndexEncrypted() {
        String encrypted = dictionaryInfo.getEncrypted();
        if (encrypted == null || encrypted.isEmpty() || "No".equalsIgnoreCase(encrypted)) {
            return false;
        }
        if ("Yes".equalsIgnoreCase(encrypted)) {
            return true;
        }
        try {
            return (Integer.parseInt(encrypted) & 0x02) > 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * Builder method to parse Header.
     *
     * @return DictionaryInfo object.
     * @throws MDException when read or parse error.
     */
    protected MDictDictionaryInfo parseHeader() throws MDException {
        byte[] word = new byte[4];
        try {
            // Header
            // LEN + UTF-16LE string + checksum
            mdInputStream.seek(0);
            mdInputStream.readFully(word);
            int headerStrLength = MDictUtils.byteArrayToInt(word);
            // 损坏/非 MDX 文件里的长度字段可能是任意值，直接分配会 OOM
            if (headerStrLength <= 0 || headerStrLength > 1024 * 1024) {
                throw new MDException("invalid header length: " + headerStrLength);
            }
            byte[] headerStringBytes = new byte[headerStrLength];
            mdInputStream.readFully(headerStringBytes);
            Adler32 adler32 = new Adler32();
            adler32.update(headerStringBytes);
            mdInputStream.readFully(word);
            long checksum = Integer.toUnsignedLong(MDictUtils.byteArrayToInt(word, ByteOrder.LITTLE_ENDIAN));
            if (checksum != adler32.getValue()) {
                throw new MDException("checksum error.");
            }
            byte[] decoded = maybeDecompressHeader(headerStringBytes);
            String headerString = new String(decoded, StandardCharsets.UTF_16LE);
            dictionaryInfo = parseHeaderAttributes(headerString);
            long keyBlockPosition = mdInputStream.tell();
            dictionaryInfo.setKeyBlockPosition(keyBlockPosition);
        } catch (IOException e) {
            throw new MDException("Parse header error", e);
        }
        return dictionaryInfo;
    }

    /**
     * 少数词库的 header 本身是 zlib 压缩的（前 4 字节为 02 00 00 00）。
     */
    private static byte[] maybeDecompressHeader(final byte[] bytes) throws MDException {
        if (bytes.length <= 8 || bytes[0] != 2 || bytes[1] != 0 || bytes[2] != 0 || bytes[3] != 0) {
            return bytes;
        }
        Inflater inflater = new Inflater();
        inflater.setInput(bytes, 8, bytes.length - 8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        try {
            while (!inflater.finished()) {
                int count = inflater.inflate(buffer);
                if (count == 0) {
                    break;
                }
                out.write(buffer, 0, count);
            }
        } catch (DataFormatException e) {
            throw new MDException("Header decompression error", e);
        } finally {
            inflater.end();
        }
        return out.toByteArray();
    }

    /**
     * 不依赖 StAX/Jackson，直接解析 header 里的 key="value" 属性。
     */
    private static MDictDictionaryInfo parseHeaderAttributes(final String header) {
        MDictDictionaryInfo info = new MDictDictionaryInfo();
        Matcher matcher = Pattern.compile("([A-Za-z0-9_]+)=\"([^\"]*)\"").matcher(header);
        while (matcher.find()) {
            String name = matcher.group(1);
            String value = unescapeXml(matcher.group(2));
            switch (name) {
                case "GeneratedByEngineVersion":
                    info.setGeneratedByEngineVersion(value);
                    break;
                case "RequiredEngineVersion":
                    info.setRequiredEngineVersion(value);
                    break;
                case "Format":
                    info.setFormat(value);
                    break;
                case "KeyCaseSensitive":
                    info.setKeyCaseSensitive(value);
                    break;
                case "StripKey":
                    info.setStripKey(value);
                    break;
                case "Encrypted":
                    info.setEncrypted(value);
                    break;
                case "RegisterBy":
                    info.setRegisterBy(value);
                    break;
                case "Description":
                    info.setDescription(value);
                    break;
                case "Title":
                    info.setTitle(value);
                    break;
                case "Encoding":
                    info.setEncoding(value);
                    break;
                case "CreationDate":
                    info.setCreationDate(value);
                    break;
                case "Compact":
                    info.setCompact(value);
                    break;
                case "Compat":
                    info.setCompat(value);
                    break;
                case "Left2Right":
                    info.setLeft2Right(value);
                    break;
                case "DataSourceFormat":
                    info.setDataSourceFormat(value);
                    break;
                case "StyleSheet":
                    info.setStyleSheet(value);
                    break;
                case "RegCode":
                    info.setRegCode(value);
                    break;
                default:
                    break;
            }
        }
        if (info.getRequiredEngineVersion() == null) {
            info.setRequiredEngineVersion(info.getGeneratedByEngineVersion());
        }
        if (info.getEncoding() == null || info.getEncoding().isEmpty()) {
            info.setEncoding("UTF-8");
        }
        if (info.getEncrypted() == null || info.getEncrypted().isEmpty()) {
            info.setEncrypted("No");
        }
        if (info.getTitle() == null || info.getTitle().isEmpty()) {
            info.setTitle("MDX Dictionary");
        }
        return info;
    }

    private static String unescapeXml(final String value) {
        return value.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&amp;", "&");
    }

    /**
     * dictionary index parser.
     *
     * @return DictionaryIndex object.
     * @throws MDException when read or parse error.
     */
    protected DictionaryData parseIndex(final byte[] password)
            throws MDException, IOException, DataFormatException {
        if (!isV2Index()) {
            parseV1Index();
            if (cachedIndex != null) {
                skipV1KeyBlocks();
                return cachedIndex;
            }
            return parseKeyBlock();
        }
        if (isHeaderEncrypted()) {
            parseEncryptedIndex(password);
        } else {
            parseV2Index();
        }
        if (cachedIndex != null) {
            // key 索引与 key block 都不必解压，直接跳到 record block 头部
            mdInputStream.seek(mdInputStream.tell() + keyIndexCompLen + keyBlocksLen);
            return cachedIndex;
        }
        return parseKeyBlock();
    }

    /** 使用已落盘的索引，跳过 key block 解析。 */
    void useIndex(final DictionaryData index) {
        cachedIndex = index;
    }

    protected String unescapeKey(final String keytext) {
        return keytext;
    }

    protected void parseV1Index() throws IOException {
        keyNumBlocks = MDictUtils.readInt(mdInputStream);
        keySum = MDictUtils.readInt(mdInputStream);
        keyIndexCompLen = MDictUtils.readInt(mdInputStream);
        keyBlocksLen = MDictUtils.readInt(mdInputStream);
    }

    protected void parseV2Index() throws MDException, IOException {
        mdInputStream.seek(dictionaryInfo.getKeyBlockPosition());
        byte[] word = new byte[4];
        Adler32 adler32 = new Adler32();
        keyNumBlocks = MDictUtils.readLong(mdInputStream, adler32);
        keySum = MDictUtils.readLong(mdInputStream, adler32);
        keyIndexDecompLen = MDictUtils.readLong(mdInputStream, adler32);
        keyIndexCompLen = MDictUtils.readLong(mdInputStream, adler32);
        keyBlocksLen = MDictUtils.readLong(mdInputStream, adler32);
        mdInputStream.readFully(word);
        int checksum = MDictUtils.byteArrayToInt(word);
        if (adler32.getValue() != checksum) {
            throw new MDException("checksum error.");
        }
    }

    protected void parseEncryptedIndex(final byte[] password) throws MDException, IOException {
        mdInputStream.seek(dictionaryInfo.getKeyBlockPosition());
        byte[] word = new byte[4];
        byte[] buf = new byte[40];
        mdInputStream.readFully(buf);
        MDBlockInputStream decrypted = MDictUtils.decompressKeyHeader(buf, password);
        Adler32 adler32 = new Adler32();
        keyNumBlocks = MDictUtils.readLong(decrypted, adler32);
        keySum = MDictUtils.readLong(decrypted, adler32);
        keyIndexDecompLen = MDictUtils.readLong(decrypted, adler32);
        keyIndexCompLen = MDictUtils.readLong(decrypted, adler32);
        keyBlocksLen = MDictUtils.readLong(decrypted, adler32);
        mdInputStream.readFully(word);
        int checksum = MDictUtils.byteArrayToInt(word);
        if (adler32.getValue() != checksum) {
            throw new MDException("checksum error.");
        }
    }

    private String readFirstLastkey(final MDInputStream input, final int size, final Charset encoding)
            throws IOException {
        String key;
        if (StandardCharsets.UTF_16LE.equals(encoding) || StandardCharsets.UTF_16.equals(encoding)) {
            key = MDictUtils.readString(input, size * 2, encoding);
            input.skip(2);
        } else {
            key = MDictUtils.readString(input, size, encoding);
            input.skip(1);
        }
        return key;
    }

    /**
     * Key Block info
     * <p>
     * +----------------------------------------------------+
     * | 02 00 00 00 | Adler32 | zlib compressed data       |
     * +----------------------------------------------------+
     * decompressed data is
     * +----------------------------------------------------+
     * | numEntries | size | entry | size | entry |.........|
     * +----------------------------------------------------+
     * each entry is
     * +-------------------------------------+
     * | compressed size | decompressed size |
     * +-------------------------------------+
     * Key blocks
     * - plain format
     * +-----------------------------------------------------------------+
     * | 00 00 00 00 | adler32 | 00 00 ... 00 | key text            | 00 |
     * +-----------------------------------------------------------------+
     * - lzo compress
     * +-----------------------------------------------------------------+
     * | 01 00 00 00 | adler32 | lzo compressed block                    |
     * +-----------------------------------------------------------------+
     * - zlib compress
     * +-----------------------------------------------------------------+
     * | 02 00 00 00 | adler32 | zlib compressed block                   |
     * +-----------------------------------------------------------------+
     *
     * - decompressed key format
     * +--------------------------------------------------+
     * | key id | key text                            |00 |
     * +--------------------------------------------------+
     *            ....
     * +--------------------------------------------------+
     * | key id | key text                            |00 |
     * +--------------------------------------------------+
     *
     */
    private DictionaryData parseKeyBlock()
            throws MDException, IOException, DataFormatException {
        Charset encoding = getDictCharset();
        numEntries = new int[(int) keyNumBlocks];
        long[] keyCompSize = new long[(int) keyNumBlocks];
        long[] keyDecompSize = new long[(int) keyNumBlocks];
        long sum = 0;
        if (isV2Index()) {
            MDInputStream indexDs = MDictUtils.decompress(mdInputStream, keyIndexCompLen, keyIndexDecompLen,
                    isIndexEncrypted());
            for (int i = 0; i < keyNumBlocks; i++) {
                numEntries[i] = (int) MDictUtils.readLong(indexDs);
                short firstSize = MDictUtils.readShort(indexDs);
                firstKeys.add(unescapeKey(readFirstLastkey(indexDs, firstSize, encoding)));
                short lastSize = MDictUtils.readShort(indexDs);
                lastKeys.add(unescapeKey(readFirstLastkey(indexDs, lastSize, encoding)));
                keyCompSize[i] = MDictUtils.readLong(indexDs);
                keyDecompSize[i] = MDictUtils.readLong(indexDs);
                sum += keyCompSize[i];
            }
        } else {
            for (int i = 0; i < keyNumBlocks; i++) {
                numEntries[i] = MDictUtils.readInt(mdInputStream);
                int firstSize = MDictUtils.readByte(mdInputStream);
                firstKeys.add(MDictUtils.readString(mdInputStream, firstSize, encoding));
                int lastSize = MDictUtils.readByte(mdInputStream);
                lastKeys.add(MDictUtils.readString(mdInputStream, lastSize, encoding));
                keyCompSize[i] = MDictUtils.readInt(mdInputStream);
                keyDecompSize[i] = MDictUtils.readInt(mdInputStream);
                sum += keyCompSize[i];
            }
        }
        if (sum != keyBlocksLen) {
            throw new MDException("Block size error.");
        }
        DictionaryDataBuilder newDataBuilder = new DictionaryDataBuilder();
        long totalKeys = 0;
        long[] collectedOffsets = isMdd() ? new long[(int) keySum] : null;
        for (int i = 0; i < keyNumBlocks; i++) {
            MDInputStream blockIns = MDictUtils.decompress(mdInputStream, keyCompSize[i], keyDecompSize[i], false);
            for (int j = 0; j < numEntries[i]; j++) {
                long offset;
                if (isV2Index()) {
                    offset = MDictUtils.readLong(blockIns);
                } else {
                    offset = MDictUtils.readInt(blockIns);
                }
                String keytext = unescapeKey(MDictUtils.readCString(blockIns, encoding));
                newDataBuilder.add(keytext, offset);
                if (collectedOffsets != null) {
                    collectedOffsets[(int) totalKeys] = offset;
                }
                totalKeys++;
            }
        }
        if (totalKeys != keySum) {
            throw new MDException("Invalid number of keys");
        }
        if (collectedOffsets != null) {
            // MDD 记录没有结束符，需要靠相邻 key 的 offset 判断每条资源的真实长度
            java.util.Arrays.sort(collectedOffsets);
            dataOffsets = collectedOffsets;
        }
        return newDataBuilder.build();
    }

    /** MDD 资源库里每条 key 对应数据的起始 offset（升序）。 */
    public long[] getDataOffsets() {
        return dataOffsets;
    }

    /** 是否是 MDD 解析器；只有 MDD 需要额外收集资源 offset。 */
    protected boolean isMdd() {
        return false;
    }

    /** V1 没有独立的 key 索引长度字段，需要读完每个 block 的描述才能跳过 key 数据。 */
    private void skipV1KeyBlocks() throws IOException {
        for (int i = 0; i < keyNumBlocks; i++) {
            MDictUtils.readInt(mdInputStream);
            int firstSize = MDictUtils.readByte(mdInputStream);
            mdInputStream.readFully(new byte[firstSize]);
            int lastSize = MDictUtils.readByte(mdInputStream);
            mdInputStream.readFully(new byte[lastSize]);
            MDictUtils.readInt(mdInputStream);
            MDictUtils.readInt(mdInputStream);
        }
        mdInputStream.seek(mdInputStream.tell() + keyBlocksLen);
    }

    protected RecordIndex parseRecordBlock() throws MDException, IOException {
        long recordNumBlocks;
        long recordNumEntries;
        long recordIndexLen;
        long recordBlockLen;
        boolean v2 = isV2Index();
        if (v2) {
            recordNumBlocks = MDictUtils.readLong(mdInputStream);
            recordNumEntries = MDictUtils.readLong(mdInputStream);
            recordIndexLen = MDictUtils.readLong(mdInputStream);
            recordBlockLen = MDictUtils.readLong(mdInputStream);
        } else {
            recordNumBlocks = MDictUtils.readInt(mdInputStream);
            recordNumEntries = MDictUtils.readInt(mdInputStream);
            recordIndexLen = MDictUtils.readInt(mdInputStream);
            recordBlockLen = MDictUtils.readInt(mdInputStream);
        }
        long indexStart = mdInputStream.tell();
        // 每个块固定 16 字节（V2）或 8 字节（V1）；整块读入后批量解析，
        // 大 MDD 可能有几十万个块，逐块调用 readLong 会在解释执行下非常慢
        long indexBytes = recordNumBlocks * (v2 ? 16 : 8);
        if (indexBytes != recordIndexLen || indexBytes > Integer.MAX_VALUE) {
            throw new MDException("Wrong index size");
        }
        byte[] raw = new byte[(int) indexBytes];
        mdInputStream.readFully(raw);
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(raw);
        int blockCount = (int) recordNumBlocks;
        long[] recordCompSize = new long[blockCount];
        long[] recordDecompSize = new long[blockCount];
        long[] recordOffsetComp = new long[blockCount];
        long[] recordOffsetDecomp = new long[blockCount + 1];
        long offsetDecomp = 0;
        long offsetComp = indexStart + recordIndexLen;
        long endOffsetComp = offsetComp + recordBlockLen;
        for (int i = 0; i < blockCount; i++) {
            if (v2) {
                recordCompSize[i] = buffer.getLong();
                recordDecompSize[i] = buffer.getLong();
            } else {
                recordCompSize[i] = buffer.getInt();
                recordDecompSize[i] = buffer.getInt();
            }
            recordOffsetComp[i] = offsetComp;
            offsetComp += recordCompSize[i];
            recordOffsetDecomp[i] = offsetDecomp;
            offsetDecomp += recordDecompSize[i];
        }
        if (offsetComp != endOffsetComp) {
            throw new MDException("Wrong index position.");
        }
        // record end of file for search
        recordOffsetDecomp[blockCount] = offsetDecomp;
        return new RecordIndex(recordCompSize, recordDecompSize, recordOffsetComp, recordOffsetDecomp,
                recordNumEntries);
    }

}
