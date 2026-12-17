package com.pedidos360.carrito.checkout;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CuponesInternoTest {

  private static final String TOKEN = "token-de-prueba";

  private HttpServer server;
  private final AtomicInteger posts = new AtomicInteger();
  private final AtomicInteger deletes = new AtomicInteger();
  private final AtomicReference<String> header = new AtomicReference<>();
  private final AtomicReference<String> cuerpo = new AtomicReference<>();
  private final AtomicReference<Integer> status = new AtomicReference<>(200);
  private final AtomicReference<String> respuesta = new AtomicReference<>("{}");

  @AfterEach
  void detenerServidor() {
    if (server != null) server.stop(0);
  }

  private CuponesInterno cliente() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/cupones/interno/reservas", exchange -> {
      header.set(exchange.getRequestHeaders().getFirst("X-P360-Cupon-Internal"));
      if ("DELETE".equals(exchange.getRequestMethod())) deletes.incrementAndGet();
      else posts.incrementAndGet();
      cuerpo.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      byte[] bytes = respuesta.get().getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      if (status.get() == 204) {
        exchange.sendResponseHeaders(204, -1);
      } else {
        exchange.sendResponseHeaders(status.get(), bytes.length);
        exchange.getResponseBody().write(bytes);
      }
      exchange.close();
    });
    server.start();
    return new CuponesInterno("http://127.0.0.1:" + server.getAddress().getPort(), TOKEN);
  }

  @Test
  void reservaExitosaEnviaHeaderYCuerpoYDevuelvePorcentaje() throws Exception {
    respuesta.set("{\"codigo\":\"TEST10\",\"descuentoPct\":15}");
    CuponesInterno cupones = cliente();
    UUID ordenId = UUID.randomUUID();

    CuponesInterno.Reserva reserva = cupones.reservar(ordenId, "TEST10");

    assertEquals("TEST10", reserva.codigo());
    assertEquals(15, reserva.descuentoPct());
    assertEquals(TOKEN, header.get());
    assertTrue(cuerpo.get().contains("\"ordenId\":\"" + ordenId + "\""), cuerpo.get());
    assertTrue(cuerpo.get().contains("\"codigo\":\"TEST10\""), cuerpo.get());
    assertEquals(0, deletes.get());
  }

  @Test
  void cuponRechazadoDevuelve400SinLiberar() throws Exception {
    CuponesInterno cupones = cliente();
    for (int codigo : List.of(400, 404)) {
      status.set(codigo);
      ResponseStatusException ex = assertThrows(ResponseStatusException.class,
          () -> cupones.reservar(UUID.randomUUID(), "MALO"));
      assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
    }
    assertEquals(0, deletes.get());
  }

  @Test
  void respuestaNoConfiableDevuelve503YLiberaHold() throws Exception {
    CuponesInterno cupones = cliente();
    List<String> cuerpos = List.of(
        "{\"codigo\":\"TEST10\",\"descuentoPct\":101}",
        "{\"codigo\":\"TEST10\",\"descuentoPct\":-1}",
        "{\"codigo\":\"TEST10\",\"descuentoPct\":null}",
        "{\"codigo\":\"OTRO\",\"descuentoPct\":10}",
        "{\"codigo\":");
    for (String cuerpoRespuesta : cuerpos) {
      respuesta.set(cuerpoRespuesta);
      ResponseStatusException ex = assertThrows(ResponseStatusException.class,
          () -> cupones.reservar(UUID.randomUUID(), "TEST10"));
      assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatusCode());
    }
    assertEquals(cuerpos.size(), deletes.get());
  }

  @Test
  void errorDelServicioDevuelve503YLiberaPosibleHold() throws Exception {
    status.set(500);
    CuponesInterno cupones = cliente();

    ResponseStatusException ex = assertThrows(ResponseStatusException.class,
        () -> cupones.reservar(UUID.randomUUID(), "TEST10"));

    assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatusCode());
    assertEquals(1, deletes.get());
  }

  @Test
  void sinTokenFallaCerradoSinTocarLaRed() throws Exception {
    cliente();
    CuponesInterno sinToken = new CuponesInterno(
        "http://127.0.0.1:" + server.getAddress().getPort(), " ");

    ResponseStatusException ex = assertThrows(ResponseStatusException.class,
        () -> sinToken.reservar(UUID.randomUUID(), "TEST10"));

    assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatusCode());

    CuponesInterno sinUrl = new CuponesInterno("", TOKEN);
    ResponseStatusException exSinUrl = assertThrows(ResponseStatusException.class,
        () -> sinUrl.reservar(UUID.randomUUID(), "TEST10"));
    assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exSinUrl.getStatusCode());
    assertEquals(0, posts.get());
    assertEquals(0, deletes.get());
  }

  @Test
  void liberarEnviaDeleteConHeaderYSilenciaErrores() throws Exception {
    CuponesInterno cupones = cliente();
    status.set(204);
    cupones.liberar(UUID.randomUUID());
    assertEquals(1, deletes.get());
    assertEquals(TOKEN, header.get());

    status.set(500);
    assertDoesNotThrow(() -> cupones.liberar(UUID.randomUUID()));
    assertEquals(2, deletes.get());
  }
}
