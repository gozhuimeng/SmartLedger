package com.javawork.SmartLedger.voice;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 面向朗读的文本清理与标点分句器，和 realtime-like 的分句规则保持一致。
 * 不在 token 边界切分，只在标点/长度回退处切分。
 */
public final class VoiceTextChunker {

	private static final String SENT_END = "。！？!?…\n";

	private static final String SEMI = "；;";

	private static final String COMMA = "，,、：:";

	private static final String CLOSERS = "”’」』）)》】\"'";

	private static final String ALL_PUNCT = SENT_END + SEMI + COMMA + CLOSERS;

	private static final Pattern HEADING_PREFIX = Pattern.compile("(?m)^\\s{0,3}#{1,6}\\s*");

	private static final Pattern BULLET_PREFIX = Pattern.compile("(?m)^\\s*[-*•]\\s+");

	private static final Pattern NUMBER_PREFIX = Pattern.compile("(?m)^\\s*\\d+[.、)]\\s+");

	private final int firstMinChars;

	private final int commaMinChars;

	private final int maxChunkChars;

	private StringBuilder buf = new StringBuilder();

	private boolean emitted;

	public VoiceTextChunker() {
		this(8, 24, 45);
	}

	public VoiceTextChunker(int firstMinChars, int commaMinChars, int maxChunkChars) {
		this.firstMinChars = firstMinChars;
		this.commaMinChars = commaMinChars;
		this.maxChunkChars = maxChunkChars;
	}

	public static String cleanTtsText(String text) {
		if (text == null) {
			return "";
		}
		String cleaned = text.replace("**", "").replace("__", "").replace("`", "");
		cleaned = HEADING_PREFIX.matcher(cleaned).replaceAll("");
		cleaned = BULLET_PREFIX.matcher(cleaned).replaceAll("");
		cleaned = NUMBER_PREFIX.matcher(cleaned).replaceAll("");
		cleaned = cleaned.replaceAll("[ \\t\\r\\f\\u000B]+", " ");
		cleaned = cleaned.replaceAll("\\s*\\n+\\s*", " ");
		return cleaned.trim();
	}

	public List<String> feed(String delta) {
		List<String> out = new ArrayList<>();
		if (delta == null || delta.isEmpty()) {
			return out;
		}
		this.buf.append(delta);
		while (true) {
			String chunk = take();
			if (chunk == null) {
				break;
			}
			if (!chunk.isEmpty()) {
				out.add(chunk);
			}
		}
		return out;
	}

	public List<String> flush() {
		String rest = cleanTtsText(this.buf.toString());
		this.buf.setLength(0);
		this.emitted = true;
		if (!meaningful(rest)) {
			return List.of();
		}
		return List.of(rest);
	}

	private String take() {
		if (this.buf.length() == 0) {
			return null;
		}
		int n = this.buf.length();
		int i = 0;
		while (i < n) {
			char ch = this.buf.charAt(i);
			if (SENT_END.indexOf(ch) >= 0 || SEMI.indexOf(ch) >= 0 || COMMA.indexOf(ch) >= 0) {
				int j = i + 1;
				while (j < n && ALL_PUNCT.indexOf(this.buf.charAt(j)) >= 0) {
					j++;
				}
				String candidate = this.buf.substring(0, j);
				int clen = contentLen(candidate);
				if (SENT_END.indexOf(ch) >= 0) {
					if (clen >= 2) {
						return emit(candidate, j);
					}
				}
				else if (SEMI.indexOf(ch) >= 0) {
					int minLen = this.emitted ? 12 : this.firstMinChars;
					if (clen >= minLen) {
						return emit(candidate, j);
					}
				}
				else {
					int minLen = this.emitted ? this.commaMinChars : this.firstMinChars;
					if (clen >= minLen) {
						return emit(candidate, j);
					}
				}
				i = j;
			}
			else {
				i++;
			}
		}

		if (contentLen(this.buf.toString()) >= this.maxChunkChars) {
			String raw = this.buf.toString();
			int prefixLen = Math.min(this.maxChunkChars, raw.length());
			String prefix = raw.substring(0, prefixLen);
			int cut = -1;
			for (char p : (COMMA + " ").toCharArray()) {
				cut = Math.max(cut, prefix.lastIndexOf(p));
			}
			if (cut < this.maxChunkChars / 2) {
				cut = this.maxChunkChars;
			}
			else {
				cut += 1;
			}
			while (cut > 1 && cut < raw.length() && isAsciiAlnum(raw.charAt(cut - 1))
					&& isAsciiAlnum(raw.charAt(cut))) {
				cut--;
			}
			if (cut < 4) {
				cut = this.maxChunkChars;
			}
			cut = Math.min(cut, raw.length());
			return emit(raw.substring(0, cut), cut);
		}
		return null;
	}

	private String emit(String chunk, int cut) {
		this.buf.delete(0, Math.min(cut, this.buf.length()));
		while (this.buf.length() > 0 && Character.isWhitespace(this.buf.charAt(0))) {
			this.buf.deleteCharAt(0);
		}
		this.emitted = true;
		String cleaned = cleanTtsText(chunk);
		return meaningful(cleaned) ? cleaned : "";
	}

	private static int contentLen(String text) {
		int count = 0;
		for (int i = 0; i < text.length(); i++) {
			if (!Character.isWhitespace(text.charAt(i))) {
				count++;
			}
		}
		return count;
	}

	private static boolean meaningful(String text) {
		for (int i = 0; i < text.length(); i++) {
			if (Character.isLetterOrDigit(text.charAt(i))) {
				return true;
			}
		}
		return false;
	}

	private static boolean isAsciiAlnum(char c) {
		return c < 128 && Character.isLetterOrDigit(c);
	}

}
