package org.dlog.webapp.db.validation;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.stream.Stream;
import org.dlog.webapp.db.rows.OwnCodePackageRow;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.summerb.validation.ValidationContextConfig;
import org.summerb.validation.ValidationContextFactory;
import org.summerb.validation.ValidationException;
import org.summerb.validation.errors.LengthMustBeLessOrEqual;

/**
 * Runs the validation through the same context factory the application uses, so the property names
 * in the errors are the real ones. How a rejected row leaves the stored set unchanged is covered by
 * {@code OwnCodePackagesIntegrationTest}.
 */
class OwnCodePackageRowValidationTest {

  private static final AnnotationConfigApplicationContext context =
      new AnnotationConfigApplicationContext(ValidationContextConfig.class);

  private final OwnCodePackageRowValidation validation =
      new OwnCodePackageRowValidation(context.getBean(ValidationContextFactory.class));

  @AfterAll
  static void closeContext() {
    context.close();
  }

  @ParameterizedTest
  @MethodSource("validBasePackages")
  void validBasePackageIsAccepted(String basePackage) {
    assertDoesNotThrow(() -> validation.validateForCreate(row(basePackage)));
  }

  @ParameterizedTest
  @MethodSource("invalidBasePackages")
  void invalidBasePackageIsRejectedWithOneErrorOnTheBasePackage(String invalid) {
    ValidationException ex =
        assertThrows(ValidationException.class, () -> validation.validateForCreate(row(invalid)));

    assertEquals(1, ex.getErrors().size());
    assertEquals("basePackage", ex.getErrors().get(0).getPropertyName());
  }

  @Test
  void tooLongBasePackageIsRejectedWithTheLengthLimit() {
    String tooLong = "a".repeat(OwnCodePackageRowValidation.MAX_BASE_PACKAGE_LENGTH) + ".";

    ValidationException ex =
        assertThrows(ValidationException.class, () -> validation.validateForCreate(row(tooLong)));

    assertEquals(1, ex.getErrors().size());
    assertEquals(LengthMustBeLessOrEqual.MESSAGE_CODE, ex.getErrors().get(0).getMessageCode());
  }

  static Stream<String> validBasePackages() {
    return Stream.of(
        "com.acme.",
        "org.example.sub.",
        "a.",
        "com.acme_test.$pkg._x9.",
        // The longest value that fits the column
        "a".repeat(OwnCodePackageRowValidation.MAX_BASE_PACKAGE_LENGTH - 1) + ".");
  }

  static Stream<String> invalidBasePackages() {
    return Stream.of(
        "",
        ".",
        "com..a.",
        "com.a...",
        "1com.a.",
        "com.a-b.",
        "com a.",
        "com.a*.",
        "com.a.Foo(.",
        " com.acme.");
  }

  private static OwnCodePackageRow row(String basePackage) {
    OwnCodePackageRow ret = new OwnCodePackageRow();
    ret.setBasePackage(basePackage);
    return ret;
  }
}
