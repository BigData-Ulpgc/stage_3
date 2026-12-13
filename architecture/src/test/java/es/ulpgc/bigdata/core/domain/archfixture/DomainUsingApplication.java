package es.ulpgc.bigdata.core.domain.archfixture;

import es.ulpgc.bigdata.core.application.archfixture.SomeUseCase;

/** Breaks the domain → application rule on purpose (HexagonalRulesBiteTest). */
public class DomainUsingApplication {
    SomeUseCase useCase;
}
