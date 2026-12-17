package com.pedidos360.carrito.checkout;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Contrato interno con ms-cupones: reserva por ordenId (hold) y liberación si el
 * checkout no confirma. Sin token configurado falla cerrado (503) sin tocar la red.
 * El token nunca se registra en logs ni en mensajes de error.
 */
@Component
public class CuponesInterno {

  private static final Logger log = LoggerFactory.getLogger(CuponesInterno.class);
  private static final String HEADER = "X-P360-Cupon-Internal";

  private final RestClient cupones;
  private final String token;
  private final boolean configurado;

  public CuponesInterno(@Value("${p360.cupones.url:http://localhost:8088}") String url,
      @Value("${p360.cupones.internal-token:}") String token) {
    this.token = token == null ? "" : token.trim();
    String base = url == null ? "" : url.trim().replaceAll("/+$", "");
    this.configurado = !this.token.isBlank() && !base.isBlank();
    var timeouts = new SimpleClientHttpRequestFactory();
    timeouts.setConnectTimeout(2000);
    timeouts.setReadTimeout(3000);
    this.cupones = RestClient.builder().baseUrl(base).requestFactory(timeouts).build();
  }

  public Reserva reservar(UUID ordenId, String codigo) {
    if (!configurado) throw noDisponible();
    try {
      Reserva reserva = cupones.post()
          .uri("/cupones/interno/reservas")
          .header(HEADER, token)
          .body(new SolicitudReserva(ordenId.toString(), codigo))
          .retrieve()
          .body(Reserva.class);
      if (!esValida(reserva, codigo)) {
        // Hubo hold pero la respuesta no permite confirmar el descuento: liberarlo.
        liberar(ordenId);
        throw noDisponible();
      }
      return new Reserva(reserva.codigo().trim(), reserva.descuentoPct());
    } catch (RestClientResponseException ex) {
      int estado = ex.getStatusCode().value();
      if (estado == 400 || estado == 404 || estado == 409) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cupón inválido");
      }
      // 5xx/401/otros: no se sabe si el hold alcanzó a crearse; soltarlo.
      liberar(ordenId);
      throw noDisponible();
    } catch (RestClientException ex) {
      // Sin respuesta confiable no se da nada por reservado; soltar un posible hold.
      liberar(ordenId);
      throw noDisponible();
    }
  }

  /** Best-effort e idempotente: nunca enmascara el error original del checkout. */
  public void liberar(UUID ordenId) {
    if (!configurado) return;
    try {
      cupones.delete()
          .uri("/cupones/interno/reservas/{ordenId}", ordenId)
          .header(HEADER, token)
          .retrieve()
          .toBodilessEntity();
    } catch (RuntimeException ex) {
      log.warn("No se pudo liberar la reserva del cupón para la orden {} ({})",
          ordenId, ex.getClass().getSimpleName());
    }
  }

  private boolean esValida(Reserva reserva, String codigoPedida) {
    return reserva != null
        && reserva.codigo() != null && !reserva.codigo().isBlank()
        && reserva.codigo().trim().equalsIgnoreCase(codigoPedida.trim())
        && reserva.descuentoPct() != null
        && reserva.descuentoPct() >= 0 && reserva.descuentoPct() <= 100;
  }

  private ResponseStatusException noDisponible() {
    return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Cupones no disponible");
  }

  private record SolicitudReserva(String ordenId, String codigo) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Reserva(String codigo, Integer descuentoPct) {}
}
