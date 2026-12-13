package tn.supcom.museum.core.model;

/** Corps interne de POST /internal/core/alerts/{id}/acknowledge : l'ADMIN qui acquitte. */
public class AlertAcknowledgement {
    public String by;

    public AlertAcknowledgement() {
    }

    public AlertAcknowledgement(String by) {
        this.by = by;
    }
}
