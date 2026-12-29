async function apiFetch(url, options = {}) {
    if (window.location.protocol === "file:") {
        throw new Error("Please open http://localhost:8080 in your browser instead of opening the HTML file directly.");
    }
    let res;
    try {
        res = await fetch(url, options);
    } catch (err) {
        throw new Error("Cannot connect to the Java server at http://localhost:8080. Make sure run.bat / AppServer is running and you are on http://localhost:8080.");
    }
    const contentType = res.headers.get("content-type") || "";
    const data = contentType.includes("application/json") ? await res.json() : await res.text();
    if (!res.ok) {
        const msg = (data && data.error) ? data.error : `Request failed (${res.status})`;
        throw new Error(msg);
    }
    return data;
}

function formatMoney(val) {
    const num = Number(val || 0);
    return "$" + num.toLocaleString("en-US", { minimumFractionDigits: 2, maximumFractionDigits: 2 });
}

function formatBytes(bytes) {
    const b = Number(bytes || 0);
    if (b < 1024) return b + " B";
    if (b < 1024 * 1024) return (b / 1024).toFixed(1) + " KB";
    return (b / (1024 * 1024)).toFixed(2) + " MB";
}

function statusBadge(status) {
    const s = (status || "Pending").toLowerCase();
    const cls = s === "paid" ? "badge-paid" : s === "overdue" ? "badge-overdue" : "badge-pending";
    return `<span class="badge ${cls}">${escapeHtml(status)}</span>`;
}

function escapeHtml(str) {
    return String(str ?? "")
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;");
}

function showToast(message, isError = false) {
    let toast = document.getElementById("app-toast");
    if (!toast) {
        toast = document.createElement("div");
        toast.id = "app-toast";
        toast.className = "toast";
        document.body.appendChild(toast);
    }
    toast.textContent = message;
    toast.style.background = isError ? "#be123c" : "#0f172a";
    toast.classList.add("show");
    clearTimeout(window.__toastTimer);
    window.__toastTimer = setTimeout(() => toast.classList.remove("show"), 3200);
}

function renderNavbar(activePage) {
    const pages = [
        { href: "index.html", id: "dashboard", label: "Dashboard" },
        { href: "properties.html", id: "properties", label: "Properties & Dropbox" },
        { href: "calculator.html", id: "calculator", label: "Tax Estimator" },
        { href: "payments.html", id: "payments", label: "Billing & Receipts" },
        { href: "analytics.html", id: "analytics", label: "Analytics & Audit" }
    ];
    const linksHtml = pages.map(p =>
        `<a href="${p.href}" class="${p.id === activePage ? "active" : ""}">${p.label}</a>`
    ).join("");

    const nav = document.createElement("nav");
    nav.className = "navbar";
    nav.innerHTML = `
        <a class="brand" href="index.html">
            <div class="brand-badge">PT</div>
            <span>PropTax Record System</span>
        </a>
        <div class="nav-links">${linksHtml}</div>
        <div class="nav-right" id="nav-auth-area">
            <a href="login.html" class="btn btn-sm" style="background:rgba(255,255,255,0.12);color:#fff;">Sign In</a>
        </div>
    `;
    document.body.prepend(nav);

    apiFetch("/api/auth/me").then(user => {
        window.__currentUser = user;
        const isOwner = user.role === "Property Owner";
        const path = window.location.pathname;
        if (isOwner && (path.endsWith("/index.html") || path === "/" || path.endsWith("/analytics.html"))) {
            window.location.href = "owner.html";
            return;
        }
        const navLinksEl = nav.querySelector(".nav-links");
        if (isOwner && navLinksEl) {
            const ownerPages = [
                { href: "owner.html", id: "dashboard", label: "My Portal" },
                { href: "properties.html", id: "properties", label: "My Properties & Dropbox" },
                { href: "calculator.html", id: "calculator", label: "Tax Estimator" },
                { href: "payments.html", id: "payments", label: "Billing & Receipts" }
            ];
            navLinksEl.innerHTML = ownerPages.map(p =>
                `<a href="${p.href}" class="${p.id === activePage ? "active" : ""}">${p.label}</a>`
            ).join("");
            const brand = nav.querySelector(".brand");
            if (brand) brand.href = "owner.html";
        }
        const area = document.getElementById("nav-auth-area");
        if (!area) return;
        area.innerHTML = `
            <div class="user-pill">
                <span>${escapeHtml(user.fullName)}</span>
                <span class="user-role">${escapeHtml(user.role)}</span>
            </div>
            <button type="button" class="btn btn-sm" style="background:rgba(255,255,255,0.12);color:#fff;" onclick="signOutUser()">Sign Out</button>
        `;
    }).catch(() => {
        if (!window.location.pathname.endsWith("login.html")) {
            window.location.href = "login.html";
        }
    });

    initChatbotWidget();
}

function initChatbotWidget() {
    if (document.getElementById("proptax-chat-fab")) return;

    const fab = document.createElement("button");
    fab.id = "proptax-chat-fab";
    fab.className = "chat-fab";
    fab.innerHTML = `<span>💬</span><span>Ask PropTax AI</span>`;

    const panel = document.createElement("div");
    panel.id = "proptax-chat-panel";
    panel.className = "chat-panel";
    panel.innerHTML = `
        <div class="chat-header">
            <div>
                <div style="font-weight:700;font-size:0.95rem;">PropTax Assistant</div>
                <div style="font-size:0.75rem;color:#94a3b8;">Connected to live MySQL records</div>
            </div>
            <button type="button" class="btn btn-sm" style="background:rgba(255,255,255,0.12);color:#fff;" id="chat-close-btn">✕</button>
        </div>
        <div class="chat-messages" id="chat-messages">
            <div class="chat-msg bot">Hi! Ask me about any parcel (e.g. <strong>TX-1002</strong>), overdue bills, tax calculations, receipts, or Document Dropbox rules.</div>
        </div>
        <div class="chat-chips" id="chat-chips">
            <button type="button" class="chat-chip" onclick="sendChatQuery('Dashboard summary')">Dashboard summary</button>
            <button type="button" class="chat-chip" onclick="sendChatQuery('Show overdue properties')">Overdue parcels</button>
            <button type="button" class="chat-chip" onclick="sendChatQuery('Status of TX-1002')">Status of TX-1002</button>
            <button type="button" class="chat-chip" onclick="sendChatQuery('Tax rates & rebates')">Tax rates</button>
        </div>
        <form class="chat-input-row" id="chat-form">
            <input type="text" id="chat-input" placeholder="Ask a question..." autocomplete="off">
            <button type="submit" class="btn btn-primary btn-sm">Send</button>
        </form>
    `;

    document.body.appendChild(fab);
    document.body.appendChild(panel);

    fab.addEventListener("click", () => {
        panel.classList.toggle("open");
        if (panel.classList.contains("open")) {
            document.getElementById("chat-input").focus();
        }
    });
    document.getElementById("chat-close-btn").addEventListener("click", () => panel.classList.remove("open"));
    document.getElementById("chat-form").addEventListener("submit", (e) => {
        e.preventDefault();
        const input = document.getElementById("chat-input");
        const text = input.value.trim();
        if (!text) return;
        input.value = "";
        sendChatQuery(text);
    });
}

function formatChatMarkdown(text) {
    return escapeHtml(text)
        .replace(/\*\*(.+?)\*\*/g, "<strong>$1</strong>")
        .replace(/\*(.+?)\*/g, "<em>$1</em>");
}

async function sendChatQuery(text) {
    const box = document.getElementById("chat-messages");
    const chips = document.getElementById("chat-chips");
    if (!box) return;

    const userBubble = document.createElement("div");
    userBubble.className = "chat-msg user";
    userBubble.textContent = text;
    box.appendChild(userBubble);
    box.scrollTop = box.scrollHeight;

    try {
        const res = await apiFetch("/api/chat", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ message: text })
        });
        const botBubble = document.createElement("div");
        botBubble.className = "chat-msg bot";
        botBubble.innerHTML = formatChatMarkdown(res.reply || "");
        box.appendChild(botBubble);
        box.scrollTop = box.scrollHeight;

        if (Array.isArray(res.suggestions) && res.suggestions.length && chips) {
            chips.innerHTML = res.suggestions.map(s =>
                `<button type="button" class="chat-chip" onclick="sendChatQuery('${escapeHtml(s).replace(/'/g, "\\'")}')">${escapeHtml(s)}</button>`
            ).join("");
        }
    } catch (err) {
        const errBubble = document.createElement("div");
        errBubble.className = "chat-msg bot";
        errBubble.textContent = "Error: " + err.message;
        box.appendChild(errBubble);
    }
}

async function signOutUser() {
    try {
        await apiFetch("/api/auth/logout", { method: "POST" });
    } catch (_) {}
    window.location.href = "login.html";
}
