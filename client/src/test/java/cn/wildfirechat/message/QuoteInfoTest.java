package cn.wildfirechat.message;

import com.alibaba.fastjson.JSONObject;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class QuoteInfoTest {

    @Test
    public void encode_writesAgreedFormat_withUidAsString() {
        QuoteInfo q = new QuoteInfo(1234567890123456789L, "u1", "杨文婷", "显示账单", 1);
        JSONObject quote = JSONObject.parseObject(q.encode()).getJSONObject("quote");
        // u 必须是字符串：Web 端 JS number 存不下 64 位 messageUid
        assertEquals("1234567890123456789", quote.get("u"));
        assertEquals("u1", quote.getString("i"));
        assertEquals("杨文婷", quote.getString("n"));
        assertEquals("显示账单", quote.getString("d"));
        assertEquals(1, quote.getIntValue("t"));
    }

    @Test
    public void parse_roundTrip() {
        QuoteInfo q = new QuoteInfo(42L, "u1", "张三", "[图片]", 3);
        QuoteInfo p = QuoteInfo.parse(q.encode());
        assertNotNull(p);
        assertEquals(42L, p.messageUid);
        assertEquals("u1", p.userId);
        assertEquals("张三", p.userDisplayName);
        assertEquals("[图片]", p.digest);
        assertEquals(3, p.contentType);
    }

    @Test
    public void parse_readsWebPayload_andNumericUid() {
        QuoteInfo p = QuoteInfo.parse("{\"quote\":{\"u\":\"9007199254740993\",\"i\":\"u1\",\"n\":\"a\",\"d\":\"b\",\"t\":1}}");
        assertNotNull(p);
        assertEquals(9007199254740993L, p.messageUid);

        QuoteInfo n = QuoteInfo.parse("{\"quote\":{\"u\":42,\"i\":\"u1\",\"n\":\"a\",\"d\":\"b\",\"t\":5}}");
        assertNotNull(n);
        assertEquals(42L, n.messageUid);
        assertEquals(5, n.contentType);
    }

    @Test
    public void parse_returnsNullForNonQuoteContent() {
        assertNull(QuoteInfo.parse(null));
        assertNull(QuoteInfo.parse(""));
        assertNull(QuoteInfo.parse("123"));
        assertNull(QuoteInfo.parse("{\"duration\":5}"));
        assertNull(QuoteInfo.parse("{\"quote\":"));
        assertNull(QuoteInfo.parse("{\"quote\":{\"i\":\"u1\"}}"));
        assertNull(QuoteInfo.parse("{\"quote\":{\"u\":\"abc\"}}"));
    }

    @Test
    public void textDigest_collapsesWhitespace_andTruncatesByCodePoint() {
        assertEquals("你好 世界", QuoteInfo.textDigest(" 你好\n\n世界 "));

        StringBuilder longText = new StringBuilder();
        StringBuilder expected = new StringBuilder();
        for (int i = 0; i < QuoteInfo.DIGEST_MAX + 5; i++) {
            longText.append("😀");
            if (i < QuoteInfo.DIGEST_MAX) expected.append("😀");
        }
        assertEquals(expected + "…", QuoteInfo.textDigest(longText.toString()));
    }
}
