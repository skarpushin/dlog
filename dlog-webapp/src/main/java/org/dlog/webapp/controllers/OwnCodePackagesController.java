package org.dlog.webapp.controllers;

import java.util.Locale;
import java.util.stream.Collectors;
import org.dlog.webapp.logs_persister.BasePackages;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.dlog.webapp.security.DLogRoles;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.security.access.annotation.Secured;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.summerb.i18n.I18nUtils;
import org.summerb.security.api.Roles;
import org.summerb.validation.ValidationException;

/**
 * Renders the page for configuring the base packages of the own code, which decide the frames of
 * the filtered stack trace the UI shows.
 */
@Controller
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG})
public class OwnCodePackagesController {
  private final OwnCodePackages ownCodePackages;
  private final MessageSource messageSource;

  public OwnCodePackagesController(OwnCodePackages ownCodePackages, MessageSource messageSource) {
    this.ownCodePackages = ownCodePackages;
    this.messageSource = messageSource;
  }

  @GetMapping("/own-code-packages")
  public String ownCodePackagesPage(
      Model model, @RequestParam(name = "saved", required = false) String saved) {
    model.addAttribute("packagesText", String.join("\n", ownCodePackages.getBasePackages()));
    model.addAttribute("saved", "true".equals(saved));
    return "own-code-packages";
  }

  /**
   * Replaces the whole set of packages. The packages are edited as free text, one per line. When
   * the validation of a row rejects one of the entered packages, the page is rendered again with
   * what was entered and the reason, and nothing is saved then.
   */
  @PostMapping("/own-code-packages")
  public String saveOwnCodePackages(Model model, OwnCodePackagesRequest request) {
    String packagesText = request.getPackages();
    try {
      ownCodePackages.replace(BasePackages.parse(packagesText));
    } catch (ValidationException e) {
      model.addAttribute("packagesText", packagesText);
      model.addAttribute("error", validationMessages(e));
      return "own-code-packages";
    }
    return "redirect:/own-code-packages?saved=true";
  }

  private String validationMessages(ValidationException e) {
    Locale locale = LocaleContextHolder.getLocale();
    return e.getErrors().stream()
        .map(error -> I18nUtils.buildMessage(error, messageSource, locale))
        .distinct()
        .collect(Collectors.joining(" "));
  }
}
