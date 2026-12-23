(() => {
  const feedback = document.querySelector("[data-shelf-navigation-feedback]");
  if (!feedback) return;

  const label = feedback.querySelector("[data-shelf-navigation-feedback-label]");

  const showFeedback = (text) => {
    if (label) label.textContent = text;
    document.body.classList.add("shelf-navigation-pending");
    document.body.setAttribute("aria-busy", "true");
    feedback.hidden = false;
  };

  document.addEventListener("click", (event) => {
    const link = event.target.closest(".shelf-navigation-link, a[data-pending-label]");
    if (
      !link ||
      event.button !== 0 ||
      event.metaKey ||
      event.ctrlKey ||
      event.shiftKey ||
      event.altKey ||
      link.target ||
      link.hasAttribute("download") ||
      link.getAttribute("aria-current") === "page"
    ) {
      return;
    }

    showFeedback(link.dataset.pendingLabel || "Opening shelf");
  });

  document.addEventListener("submit", (event) => {
    if (!event.defaultPrevented && event.target.matches("form[data-pending-label]")) {
      showFeedback(event.target.dataset.pendingLabel);
    }
  });

  window.addEventListener("pageshow", () => {
    document.body.classList.remove("shelf-navigation-pending");
    document.body.removeAttribute("aria-busy");
    feedback.hidden = true;
  });
})();
