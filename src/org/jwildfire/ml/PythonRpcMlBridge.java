/*
  JWildfire - an image and animation processor written in Java 
  Copyright (C) 1995-2011 Andreas Maschke

  This is free software; you can redistribute it and/or modify it under the terms of the GNU Lesser 
  General Public License as published by the Free Software Foundation; either version 2.1 of the 
  License, or (at your option) any later version.
 
  This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without 
  even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU 
  Lesser General Public License for more details.

  You should have received a copy of the GNU Lesser General Public License along with this software; 
  if not, write to the Free Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
  02110-1301 USA.
*/

package org.jwildfire.ml;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/**
 * Local Python inference RPC bridge (HTTP/JSON) — Phase 3 infrastructure per
 * the roadmap's DO rule ("use a local Python inference RPC bridge (HTTP/JSON)
 * for heavy ML": rembg, RIFE/FILM, ESRGAN, Stable Diffusion, ...). The Python
 * side owns the ML stack; JWildfire calls it over loopback:
 *
 * <pre>
 *   GET  {endpoint}/health  -&gt; 2xx when the service is up
 *   POST {endpoint}/infer   -&gt; body {"model":id,"data":[...],"shape":[...]}
 *                              response {"data":[...],"shape":[...]}
 * </pre>
 *
 * The service is expected to bind loopback only. All calls are synchronous;
 * heavy jobs belong on the caller's worker thread.
 */
public final class PythonRpcMlBridge implements MlBridge {

  public static final String DEFAULT_ENDPOINT = "http://127.0.0.1:8765";

  private final String endpoint;
  private final HttpClient client;
  private final Duration requestTimeout;

  public PythonRpcMlBridge() {
    this(DEFAULT_ENDPOINT, Duration.ofSeconds(30));
  }

  public PythonRpcMlBridge(String endpoint, Duration requestTimeout) {
    if (endpoint == null) {
      throw new IllegalArgumentException("endpoint == null");
    }
    String trimmed = endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
    if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
      throw new IllegalArgumentException("endpoint must be http(s): " + endpoint);
    }
    this.endpoint = trimmed;
    this.requestTimeout = requestTimeout;
    this.client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(2))
        .build();
  }

  public String endpoint() {
    return endpoint;
  }

  @Override
  public boolean isAvailable() {
    try {
      HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint + "/health"))
          .timeout(Duration.ofSeconds(2))
          .GET()
          .build();
      HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
      return resp.statusCode() / 100 == 2;
    }
    catch (Exception e) {
      return false;
    }
  }

  @Override
  public MlTensor infer(String modelId, MlTensor input, Map<String, Double> params) throws MlException {
    if (modelId == null || modelId.isBlank()) {
      throw new IllegalArgumentException("modelId required");
    }
    if (input == null) {
      throw new IllegalArgumentException("input == null");
    }
    Objects.requireNonNull(params, "params == null");
    String body = MlJson.encodeRequest(modelId, input, params);
    try {
      HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint + "/infer"))
          .timeout(requestTimeout)
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(body))
          .build();
      HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
      if (resp.statusCode() / 100 != 2) {
        throw new MlException("inference service returned HTTP " + resp.statusCode());
      }
      return MlJson.decodeResponse(resp.body());
    }
    catch (MlException e) {
      throw e;
    }
    catch (Exception e) {
      throw new MlException("inference call failed: " + e.getMessage(), e);
    }
  }

  @Override
  public void close() {
    client.close();
  }
}
