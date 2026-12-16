package com.flight.util;

/**
 * CSV 导出相关常量与工具。
 */
public final class CsvUtils {

    /** UTF-8 BOM：Excel 打开无 BOM 的 UTF-8 CSV 会乱码，导出时需先写入该字节序列。 */
    private static final byte[] UTF8_BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    /**
     * 触发公式注入的起始字符（OWASP CSV Injection）。
     *
     * <p>除 {@code = + - @} 之外，还必须包含制表符与回车：Excel 在解析单元格时会
     * 先吃掉前导空白，因此 {@code "\t=1+1"} 与 {@code "\r=1+1"} 同样会被当成公式执行。</p>
     */
    private static final char[] FORMULA_TRIGGERS = {'=', '+', '-', '@', '\t', '\r'};

    private CsvUtils() {
    }

    /**
     * 返回 UTF-8 BOM 字节序列的副本。
     *
     * <p>返回副本而非共享数组，避免调用方意外修改这份全局常量。</p>
     *
     * @return UTF-8 BOM 的三个字节
     */
    public static byte[] utf8Bom() {
        return UTF8_BOM.clone();
    }

    /**
     * 转义一个 CSV 字段值（结构转义 + 公式注入防护）。
     *
     * <p>两个导出路径（{@code AdminService.csvEscape} 与 {@code ExportService.escapeCsv}）
     * 曾各自实现同一段逻辑，且都只检查 {@code charAt(0)}、只对 {@code \n} 加引号，
     * 于是留下两个真实缺陷：</p>
     *
     * <ol>
     *   <li><b>公式注入可绕过</b>：{@code "\t=cmd|'/c calc'!A1"} 的首字符是制表符而非
     *       {@code =}，因此不会被 {@code '} 中和；Excel 忽略前导空白后仍会执行它。</li>
     *   <li><b>裸 CR 行注入</b>：引号包裹条件只查 {@code \n} 不查 {@code \r}，于是
     *       {@code "abc\rINJECTED-ROW"} 不会被引号包裹，Excel 在此断行 —— 攻击者可以
     *       凭空伪造出额外的 CSV 行（例如伪造一笔订单金额）。</li>
     * </ol>
     *
     * <p>现在统一在此实现：公式判定跳过前导空白后再看首字符，引号包裹同时覆盖
     * {@code \r} 与 {@code \n}。</p>
     *
     * @param value 原始字段值，可为 {@code null}
     * @return 可直接写入 CSV 的字段文本
     */
    public static String escapeCsv(String value) {
        if (value == null) {
            return "";
        }
        String escaped = value;

        // 公式注入防护：跳过前导空白（空格/制表符/回车/换行）后再判断首字符，
        // 否则 "\t=1+1"、" =1+1"、"\r=1+1" 都能绕过 charAt(0) 的检查。
        int probe = 0;
        while (probe < escaped.length() && isLeadingBlank(escaped.charAt(probe))) {
            probe++;
        }
        if (probe < escaped.length() && isFormulaTrigger(escaped.charAt(probe))) {
            escaped = "'" + escaped;
        }

        // 结构转义：逗号、双引号、CR、LF 任一出现都必须整段加引号，
        // 否则 Excel 会在 CR 处断行，造成行注入。
        if (escaped.indexOf(',') >= 0
                || escaped.indexOf('"') >= 0
                || escaped.indexOf('\r') >= 0
                || escaped.indexOf('\n') >= 0) {
            return "\"" + escaped.replace("\"", "\"\"") + "\"";
        }
        return escaped;
    }

    private static boolean isLeadingBlank(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    private static boolean isFormulaTrigger(char c) {
        for (char trigger : FORMULA_TRIGGERS) {
            if (c == trigger) {
                return true;
            }
        }
        return false;
    }
}
