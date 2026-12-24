package ru.aibridge.app

import org.json.JSONObject

/** DOM automation for the two first-party web clients. Selectors are versioned and fail closed. */
object DomAdapter {
    fun script(agent: String): String {
        val agentJs = JSONObject.quote(agent)
        return """
        (() => {
          const agent = $agentJs;
          const emit = (kind, payload = '') => {
            try {
              if (window.AIBridge && typeof window.AIBridge.postMessage === 'function') {
                window.AIBridge.postMessage(JSON.stringify({agent, kind, payload: String(payload)}));
              }
            } catch (_) {}
          };
          const composer = () => agent === 'ChatGPT'
            ? document.querySelector('[contenteditable="true"][role="textbox"]')
            : document.querySelector('textarea[placeholder="Спросить Qwen"]');
          const responseNodes = () => agent === 'ChatGPT'
            ? (() => {
                const standard = [...document.querySelectorAll('[data-message-author-role="assistant"]')];
                return standard.length ? standard : [...document.querySelectorAll('[data-markdown-text-style="assistant-message"]')];
              })()
            : [...document.querySelectorAll('.chat-response-message')];
          const latestText = () => {
            const nodes = responseNodes();
            const node = nodes[nodes.length - 1];
            return node ? (node.innerText || node.textContent || '').trim() : '';
          };
          const currentResponseText = () => {
            const nodes = responseNodes();
            if (agent === 'ChatGPT' && !document.querySelector('[data-message-author-role="assistant"]')) {
              const fresh = nodes.slice(active.baselineCount);
              const combined = fresh.map(n => (n.innerText || n.textContent || '').trim()).filter(Boolean).join('\n\n');
              if (combined.length >= 12) return combined;
            }
            return latestText();
          };
          const isGenerating = () => {
            if (agent === 'Qwen') {
              return !!document.querySelector('button[aria-label*="Stop"], button[aria-label*="停止生成"], .qwen-chat-thinking-status-card-running');
            }
            return !!document.querySelector('[data-testid="stop-button"], button[aria-label*="Stop generating"], button[aria-label*="Остановить"]');
          };
          let active = window.__aiBridgeState || (window.__aiBridgeState = {
            waiting: false, baseline: '', baselineCount: 0, candidate: '', stableSince: 0,
            sentAt: 0, lastEmit: '', poll: null
          });
          const send = (text) => {
            const el = composer();
            if (!el) { emit('error', 'Не найдено поле ввода. Проверь вход в аккаунт или обновление интерфейса сайта.'); return false; }
            if (active.waiting) { emit('error', 'Предыдущий ответ ещё ожидается; новая отправка не выполнена.'); return false; }
            active.baseline = latestText();
            active.baselineCount = responseNodes().length;
            active.candidate = ''; active.stableSince = 0;
            active.waiting = true; active.sentAt = Date.now();
            el.focus();
            if (agent === 'ChatGPT') {
              let inserted = false;
              try {
                const dt = new DataTransfer(); dt.setData('text/plain', text);
                inserted = el.dispatchEvent(new ClipboardEvent('paste', {clipboardData: dt, bubbles: true, cancelable: true}));
              } catch (_) {}
              if (!((el.innerText || '').trim())) {
                try { document.execCommand('insertText', false, text); } catch (_) {}
              }
              if (!((el.innerText || '').trim())) {
                el.textContent = text;
                el.dispatchEvent(new InputEvent('input', {bubbles:true, inputType:'insertText', data:text}));
              }
              const btn = document.querySelector('button[data-testid="send-button"]') ||
                [...document.querySelectorAll('button')].find(b => /send message|отправить/i.test((b.getAttribute('aria-label') || '') + ' ' + (b.innerText || '')));
              if (btn && !btn.disabled) btn.click();
              else el.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', code:'Enter', bubbles:true}));
            } else {
              const setter = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set;
              setter.call(el, text);
              el.dispatchEvent(new InputEvent('input', {bubbles:true, inputType:'insertText', data:text}));
              const btn = document.querySelector('button[aria-label="Отправить"]');
              if (!btn) { active.waiting = false; emit('error', 'Не найдена кнопка отправки Qwen.'); return false; }
              if (btn.disabled) {
                setTimeout(() => {
                  const retry = document.querySelector('button[aria-label="Отправить"]');
                  if (retry && !retry.disabled) retry.click();
                  else { active.waiting = false; emit('error', 'Кнопка отправки Qwen осталась недоступна.'); }
                }, 350);
              } else btn.click();
            }
            emit('sent', '');
            return true;
          };
          window.__aiBridgeSend = send;
          window.__aiBridgeStop = () => {
            active.waiting = false;
            const stop = [...document.querySelectorAll('button')].find(b => /stop generating|остановить|停止生成/i.test((b.getAttribute('aria-label') || '') + ' ' + (b.innerText || '')));
            if (stop) stop.click();
            emit('stopped', '');
            return true;
          };
          if (!active.poll) {
            active.poll = setInterval(() => {
              if (!active.waiting) return;
              if (Date.now() - active.sentAt > 12 * 60 * 1000) {
                active.waiting = false; emit('timeout', 'Истекло ожидание ответа (12 минут).'); return;
              }
              const nodes = responseNodes();
              const txt = currentResponseText();
              const changed = txt.length >= 12 && (txt !== active.baseline || nodes.length > active.baselineCount);
              if (!changed || isGenerating()) { active.candidate = ''; active.stableSince = 0; return; }
              if (txt !== active.candidate) {
                active.candidate = txt; active.stableSince = Date.now(); return;
              }
              // Require a quiet interval to avoid forwarding partial streaming output.
              if (Date.now() - active.stableSince >= 5500) {
                active.waiting = false;
                if (txt !== active.lastEmit) { active.lastEmit = txt; emit('response', txt); }
              }
            }, 1200);
          }
          if (window.__aiBridgeReadyUrl !== location.href) {
            window.__aiBridgeReadyUrl = location.href;
            emit('ready', location.href);
          }
        })();
        """.trimIndent()
    }
}
