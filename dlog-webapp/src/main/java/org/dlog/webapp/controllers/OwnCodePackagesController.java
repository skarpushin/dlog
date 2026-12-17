package org.dlog.webapp.controllers;

import java.util.List;
import org.dlog.webapp.config.DLogRoles;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.springframework.security.access.annotation.Secured;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.summerb.security.api.Roles;

/**
 * Page for configuring the base packages of the own code, used by the exception hash calculation.
 */
@Controller
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG})
public class OwnCodePackagesController {
  private final OwnCodePackages ownCodePackages;

  public OwnCodePackagesController(OwnCodePackages ownCodePackages) {
    this.ownCodePackages = ownCodePackages;
  }

  @GetMapping("/own-code-packages")
  public String ownCodePackagesPage(
      Model model, @RequestParam(name = "saved", required = false) String saved) {
    model.addAttribute("packagesText", String.join("\n", ownCodePackages.get()));
    model.addAttribute("saved", "true".equals(saved));
    return "own-code-packages";
  }

  /**
   * Replaces the whole set: the packages are edited as free text, one per line. An invalid entry
   * re-renders the page with what was entered, nothing is saved then.
   */
  @PostMapping("/own-code-packages")
  public String saveOwnCodePackages(
      Model model, @RequestParam(name = "packages", required = false) String packagesText) {
    List<String> basePackages;
    try {
      basePackages = OwnCodePackages.parseBasePackages(packagesText);
    } catch (IllegalArgumentException e) {
      model.addAttribute("packagesText", packagesText);
      model.addAttribute("error", e.getMessage());
      return "own-code-packages";
    }

    ownCodePackages.replace(basePackages);
    return "redirect:/own-code-packages?saved=true";
  }
}
