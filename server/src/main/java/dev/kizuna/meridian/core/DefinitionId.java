package dev.kizuna.meridian.core;

import dev.kizuna.meridian.error.MeridianErrors;
import dev.kizuna.meridian.error.MeridianErrors.Data;

/** 跨附属包的内容标识；局部模块标识另外限定在所属身体内。 */
public record DefinitionId(String value) {
    public DefinitionId {
        // 身体协议反复校验同一种格式，逐字符检查，不走正则引擎。
        if (value == null || !wellFormed(value)) {
            throw MeridianErrors.invalid(Data.CONTENT_ID_FORMAT);
        }
    }

    private static boolean wellFormed(String value) {
        // 等同 [a-z0-9_.-]+:[a-z0-9_./-]+，斜杠只许出现在冒号之后。
        int colon = value.indexOf(':');
        if (colon <= 0 || colon == value.length() - 1 || !DataChecks.idCharacters(value, 0, colon)) {
            return false;
        }
        int from = colon + 1;
        for (int slash = value.indexOf('/', from); slash >= 0; slash = value.indexOf('/', from)) {
            if (!DataChecks.idCharacters(value, from, slash)) {
                return false;
            }
            from = slash + 1;
        }
        return DataChecks.idCharacters(value, from, value.length());
    }
}
