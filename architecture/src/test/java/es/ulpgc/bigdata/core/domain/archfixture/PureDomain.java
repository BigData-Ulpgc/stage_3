package es.ulpgc.bigdata.core.domain.archfixture;

import java.util.List;

/** Follows the core rule (HexagonalRulesBiteTest): only the JDK and the core. */
public record PureDomain(List<String> terms) {
}
