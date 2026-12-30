import { StrictMode } from "react";
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import { AuthProvider } from "./AuthContext";
import { keycloak } from "./keycloak";

// Stands in for the one thing about Keycloak that matters here: a second init throws.
vi.mock("./keycloak", () => {
  let started = false;
  return {
    keycloak: {
      init: vi.fn(() => {
        if (started) throw new Error("A 'Keycloak' instance can only be initialized once.");
        started = true;
        return Promise.resolve(true);
      }),
      updateToken: vi.fn(() => Promise.resolve(true)),
      login: vi.fn(),
      logout: vi.fn(),
    },
    roles: () => ["RADIOLOGIST"],
    displayName: () => "Rita Radiologist",
  };
});

afterEach(cleanup);

it("signs in once under StrictMode, which runs every effect twice", async () => {
  render(
    <StrictMode>
      <AuthProvider>
        <p>the app</p>
      </AuthProvider>
    </StrictMode>,
  );
  expect(await screen.findByText("the app")).toBeTruthy();
  expect(keycloak.init).toHaveBeenCalledTimes(1);
});
