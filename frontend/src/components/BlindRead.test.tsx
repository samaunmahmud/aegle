import axe from "axe-core";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { api, ApiError } from "../api/client";
import { BlindReadForm, BlindReadNote } from "./BlindRead";

vi.mock("../api/client", () => ({
  api: { blindRead: vi.fn(), openEarly: vi.fn() },
  ApiError: class extends Error {
    constructor(
      public status: number,
      message: string,
    ) {
      super(message);
    }
  },
}));

const sealed = { pending: false, options: [], label: "NORMAL", reader: "Dr R", at: "2026-12-26T10:00:00Z", openedEarlyReason: null };

// jsdom does no layout, so it cannot judge contrast. That was checked in a real browser instead.
const rules = { "color-contrast": { enabled: false } };

afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});

describe("reading before the AI's answer is shown", () => {
  it("chooses nothing in advance and will not send an empty reading", () => {
    render(<BlindReadForm studyId="s1" options={["NORMAL", "PNEUMONIA"]} onOpened={vi.fn()} />);

    const choices = screen.getAllByRole("radio") as HTMLInputElement[];
    expect(choices.map((c) => c.value)).toEqual(["NORMAL", "PNEUMONIA", "NONE_OF_THESE"]);
    expect(choices.some((c) => c.checked)).toBe(false);
    expect((screen.getByRole("button", { name: /save my reading/i }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("saves the reading, then asks for the study again", async () => {
    vi.mocked(api.blindRead).mockResolvedValue(sealed);
    const onOpened = vi.fn();
    render(<BlindReadForm studyId="s1" options={["NORMAL", "PNEUMONIA"]} onOpened={onOpened} />);

    fireEvent.click(screen.getByLabelText("Normal"));
    fireEvent.click(screen.getByRole("button", { name: /save my reading/i }));

    await waitFor(() => expect(onOpened).toHaveBeenCalledTimes(1));
    expect(api.blindRead).toHaveBeenCalledWith("s1", "NORMAL");
  });

  it("always lets a clinician through, for a reason", async () => {
    vi.mocked(api.openEarly).mockResolvedValue(sealed);
    const onOpened = vi.fn();
    render(<BlindReadForm studyId="s1" options={["NORMAL"]} onOpened={onOpened} />);

    fireEvent.click(screen.getByRole("button", { name: /i need the ai's answer now/i }));
    const show = screen.getByRole("button", { name: /show the ai's answer$/i }) as HTMLButtonElement;
    expect(show.disabled).toBe(true);
    fireEvent.change(screen.getByLabelText(/why do you need it now/i), { target: { value: "Deteriorating" } });
    fireEvent.click(show);

    await waitFor(() => expect(onOpened).toHaveBeenCalled());
    expect(api.openEarly).toHaveBeenCalledWith("s1", "Deteriorating");
  });

  it("keeps the choice and says nothing was recorded when saving fails", async () => {
    vi.mocked(api.blindRead).mockRejectedValue(new Error("offline"));
    render(<BlindReadForm studyId="s1" options={["NORMAL"]} onOpened={vi.fn()} />);

    fireEvent.click(screen.getByLabelText("Normal"));
    fireEvent.click(screen.getByRole("button", { name: /save my reading/i }));

    expect((await screen.findByRole("alert")).textContent).toContain("has not been recorded");
    expect((screen.getByLabelText("Normal") as HTMLInputElement).checked).toBe(true);
  });

  it("moves on when a colleague read it first", async () => {
    vi.mocked(api.blindRead).mockRejectedValue(new ApiError(409, "Someone else has just read this study"));
    const onOpened = vi.fn();
    render(<BlindReadForm studyId="s1" options={["NORMAL"]} onOpened={onOpened} />);

    fireEvent.click(screen.getByLabelText("Normal"));
    fireEvent.click(screen.getByRole("button", { name: /save my reading/i }));

    await waitFor(() => expect(onOpened).toHaveBeenCalled());
  });

  it("has no accessibility violations, with the way out open or shut", async () => {
    const { container } = render(<BlindReadForm studyId="s1" options={["NORMAL", "PNEUMONIA"]} onOpened={vi.fn()} />);
    expect((await axe.run(container, { rules })).violations).toEqual([]);
    fireEvent.click(screen.getByRole("button", { name: /i need the ai's answer now/i }));
    expect((await axe.run(container, { rules })).violations).toEqual([]);
  });

  it("keeps what was written beside the answer, and says when nothing was", () => {
    const { rerender, container } = render(<BlindReadNote blind={sealed} />);
    expect(container.textContent).toContain("Normal");
    rerender(<BlindReadNote blind={{ ...sealed, label: null, openedEarlyReason: "Deteriorating" }} />);
    expect(container.textContent).toContain("opened before a reading: “Deteriorating”");
  });
});
