/*
 * Module  : ControlTokenRequired
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.control;

import jakarta.ws.rs.NameBinding;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Routes du pont de commandes Node-RED : jeton dedie X-Control-Token (jamais le jeton d'ingestion). */
@NameBinding
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface ControlTokenRequired {
}
