package org.dlog.webapp.controllers;

import org.dlog.webapp.inbound.via_own_server.IngestionCredentials;
import org.dlog.webapp.security.DLogRoles;
import org.dlog.webapp.utils.ValidationErrorMessages;
import org.springframework.context.MessageSource;
import org.springframework.security.access.annotation.Secured;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.summerb.easycrud.exceptions.EntityNotFoundException;
import org.summerb.security.api.Roles;
import org.summerb.validation.ValidationException;

/**
 * Renders the page which lists the ingestion credentials and lets the user add a credential, change
 * the password of one and delete one.
 */
@Controller
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG_CONFIGURE})
public class IngestionCredentialsController {
  private final IngestionCredentials ingestionCredentials;
  private final MessageSource messageSource;

  public IngestionCredentialsController(
      IngestionCredentials ingestionCredentials, MessageSource messageSource) {
    this.ingestionCredentials = ingestionCredentials;
    this.messageSource = messageSource;
  }

  /** Names the change which the page reports as the last one made through it. */
  public enum Done {
    ADDED("Added."),
    PASSWORD_CHANGED("Password changed."),
    DELETED("Deleted.");

    private final String message;

    Done(String message) {
      this.message = message;
    }

    /**
     * @return the text which the page shows for this change
     */
    public String getMessage() {
      return message;
    }
  }

  @GetMapping("/ingestion-credentials")
  public String ingestionCredentialsPage(
      Model model, @RequestParam(name = "done", required = false) Done done) {
    return showPage(model, done);
  }

  /**
   * Adds a credential. When the validation rejects the username or the password, the page is
   * rendered again with what was entered and the reason, and nothing is stored then.
   */
  @PostMapping("/ingestion-credentials")
  public String addIngestionCredential(Model model, IngestionCredentialRequest request) {
    try {
      ingestionCredentials.add(request.getUsername(), request.getPassword());
    } catch (ValidationException e) {
      model.addAttribute("username", request.getUsername());
      return showPageWithError(model, ValidationErrorMessages.messagesOf(e, messageSource));
    }
    return "redirect:/ingestion-credentials?done=" + Done.ADDED.name();
  }

  /**
   * Changes the password of a credential. When the validation rejects the password, the page is
   * rendered again with the reason, and the password stays as it was.
   */
  @PostMapping("/ingestion-credentials/{id}/password")
  public String changeIngestionCredentialPassword(
      @PathVariable("id") long id, Model model, IngestionCredentialPasswordRequest request) {
    try {
      ingestionCredentials.changePassword(id, request.getPassword());
    } catch (ValidationException e) {
      return showPageWithError(model, ValidationErrorMessages.messagesOf(e, messageSource));
    }
    return "redirect:/ingestion-credentials?done=" + Done.PASSWORD_CHANGED.name();
  }

  @PostMapping("/ingestion-credentials/{id}/delete")
  public String deleteIngestionCredential(@PathVariable("id") long id) {
    ingestionCredentials.delete(id);
    return "redirect:/ingestion-credentials?done=" + Done.DELETED.name();
  }

  /**
   * Answers a change of a credential which does not exist anymore, most likely because another user
   * deleted it in the meantime.
   */
  @ExceptionHandler(EntityNotFoundException.class)
  public String ingestionCredentialNotFound(Model model) {
    return showPageWithError(model, "The credential does not exist anymore.");
  }

  private String showPageWithError(Model model, String error) {
    model.addAttribute("error", error);
    return showPage(model, null);
  }

  private String showPage(Model model, Done done) {
    model.addAttribute("credentials", ingestionCredentials.findAll());
    model.addAttribute("done", done == null ? null : done.getMessage());
    return "ingestion-credentials";
  }
}
