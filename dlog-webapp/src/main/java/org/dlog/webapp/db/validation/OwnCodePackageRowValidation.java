package org.dlog.webapp.db.validation;

import java.util.regex.Pattern;
import org.dlog.webapp.db.rows.OwnCodePackageRow;
import org.summerb.easycrud.validation.EasyCrudValidationStrategyAbstract;
import org.summerb.validation.ValidationContext;
import org.summerb.validation.ValidationContextFactory;
import org.summerb.validation.errors.LengthMustBeLessOrEqual;
import org.summerb.validation.errors.MustMatchPattern;

/**
 * Validates a base package of the own code before it is stored. The value must be a package prefix
 * terminated with a dot, e.g. {@code com.example.}, and it must fit the database column.
 */
public class OwnCodePackageRowValidation
    extends EasyCrudValidationStrategyAbstract<OwnCodePackageRow> {

  /**
   * Holds the length limit of the database column; the stored value includes the terminating dot.
   */
  static final int MAX_BASE_PACKAGE_LENGTH = 255;

  private static final Pattern BASE_PACKAGE_PREFIX =
      Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*\\.");

  public OwnCodePackageRowValidation(ValidationContextFactory validationContextFactory) {
    this.validationContextFactory = validationContextFactory;
  }

  @Override
  protected void validate(OwnCodePackageRow row, ValidationContext<OwnCodePackageRow> ctx) {
    if (ctx.hasText(OwnCodePackageRow::getBasePackage)) {
      ctx.matches(
          OwnCodePackageRow::getBasePackage,
          OwnCodePackageRowValidation::isBasePackagePrefix,
          MustMatchPattern.MESSAGE_CODE);
      if (row.getBasePackage().length() > MAX_BASE_PACKAGE_LENGTH) {
        ctx.add(
            OwnCodePackageRow::getBasePackage,
            LengthMustBeLessOrEqual.MESSAGE_CODE,
            MAX_BASE_PACKAGE_LENGTH);
      }
    }
  }

  private static boolean isBasePackagePrefix(String value) {
    return BASE_PACKAGE_PREFIX.matcher(value).matches();
  }
}
