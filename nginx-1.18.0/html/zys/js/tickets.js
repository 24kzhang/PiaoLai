import { categories, categoryFor, cities, cityFor, sampleEvents } from './catalog.js';

const get = id => document.getElementById(id);
const dialog = get('dialog');
const dialogBody = get('dialog-body');
const icon = name => `<span class="icon ${name}" aria-hidden="true"></span>`;
const escape = value => String(value ?? '').replace(/[&<>"']/g, char => ({
  '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
})[char]);
const currency = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 2 });
const priceText = amount => `¥${currency.format(amount)}`;
const categoryName = id => categories.find(category => category.id === id)?.name ?? '演出';
const events = new Map(sampleEvents.map(event => [event.id, event]));
const state = {
  category: '', city: '全国', query: '', sort: 'recommended', liveOnly: false,
  token: readStorage(sessionStorage, 'token', ''), account: null,
  liveStatus: 'idle', codesUntil: new Map(), buying: new Set(), draft: null,
};

function readStorage(storage, key, fallback) {
  try {
    const value = storage.getItem(key);
    return value === null ? fallback : key === 'token' ? value : JSON.parse(value);
  } catch {
    return fallback;
  }
}

function writeStorage(storage, key, value) {
  try {
    storage.setItem(key, key === 'token' ? value : JSON.stringify(value));
    return true;
  } catch {
    return false;
  }
}

async function api(path, { method = 'GET', data, auth = false, order = false } = {}) {
  const headers = { Accept: 'application/json' };
  if (auth && state.token) headers.authorization = state.token;
  if (data) headers['Content-Type'] = 'application/json';
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 6000);
  try {
    let response;
    try {
      response = await fetch(`/api${path}`, { method, headers, body: JSON.stringify(data), signal: controller.signal });
    } catch {
      throw new Error(order ? '暂未收到抢票结果，重复提交前请先核对订单。' : '连接服务超时，请稍后重试。');
    }
    if (response.status === 401) {
      const error = new Error('请先登录。');
      error.status = 401;
      throw error;
    }
    if (!response.ok) throw new Error(order ? '暂未收到抢票结果，重复提交前请先核对订单。' : '服务暂时不可用，请稍后重试。');
    let result;
    try {
      const body = await response.text();
      // 后端以 JSON 数值返回长整数订单号，先保留原始数字再解析。
      result = JSON.parse(order ? body.replace(/("data"\s*:\s*)(\d+)(?=\s*[,}])/, '$1"$2"') : body);
    } catch {
      throw new Error(order ? '暂未收到抢票结果，重复提交前请先核对订单。' : '服务响应异常，请稍后重试。');
    }
    if (!result.success) throw new Error(result.errorMsg || '操作未完成，请稍后重试。');
    return result.data;
  } finally {
    clearTimeout(timer);
  }
}

function inChinaTime(value) {
  if (!value) return NaN;
  return Date.parse(/(?:Z|[+-]\d{2}:?\d{2})$/i.test(value) ? value : `${value}+08:00`);
}

function availability(ticket, now = Date.now()) {
  if (Number(ticket.type) !== 1) return '暂未开放在线购票';
  const start = inChinaTime(ticket.beginTime);
  const end = inChinaTime(ticket.endTime);
  if (Number.isFinite(end) && end <= now) return '售票已结束';
  if (Number.isFinite(start) && start > now) return '尚未开售';
  if (ticket.stock === undefined || ticket.stock === null) return '库存待确认';
  if (Number(ticket.stock) <= 0) return '已售罄';
  return '';
}

function imagePath(shop) {
  const first = shop.images?.split(',')[0]?.trim();
  if (!first) return '';
  if (/^\/?imgs\//.test(first)) return `./${first.replace(/^\//, '')}`;
  return /^https:\/\//i.test(first) ? first : '';
}

function eventFromTicket(shop, ticket, type) {
  if (!ticket.title || /代金券|优惠券|抵扣券|折扣券|兑换券|小食|停车券/.test(ticket.title)) return null;
  const explicitCategory = categoryFor(ticket.title);
  if (!explicitCategory && !/票|场次|专场|放映|演出/.test(ticket.title)) return null;
  const category = explicitCategory || type;
  const amount = ticket.payValue;
  if (!category || !ticket.id || amount == null || !Number.isFinite(Number(amount)) || Number(amount) < 0) return null;
  return {
    id: `ticket-${shop.id}-${ticket.id}`, category: category.id, title: ticket.title,
    venue: shop.name, city: cityFor(shop), address: shop.address, image: imagePath(shop),
    description: ticket.subTitle, price: Number(amount) / 100, shopId: shop.id, ticket,
  };
}

async function listShops(source) {
  const shops = new Map();
  for (let page = 1; ; page += 1) {
    const results = await api(`${source.path}&current=${page}`) || [];
    const previousCount = shops.size;
    for (const shop of results) {
      if (shop.id) shops.set(String(shop.id), shop);
    }
    if (results.length < source.size || shops.size === previousCount) return shops.values();
  }
}

async function loadLive() {
  if (state.liveStatus === 'loading') return;
  state.liveStatus = 'loading';
  renderCatalog();
  try {
    const availableEvents = new Map();
    const types = await api('/shop-type/list') || [];
    const sources = types.flatMap(type => {
      const category = categoryFor(type.name || '');
      return category ? [{ category, size: 5, path: `/shop/of/type?typeId=${encodeURIComponent(type.id)}` }] : [];
    });
    for (const category of categories) {
      for (const name of [category.name, ...(category.venues || [])]) {
        sources.push({ category, size: 10, path: `/shop/of/name?name=${encodeURIComponent(name)}` });
      }
    }
    const shops = new Map();
    let partial = false;
    for (let offset = 0; offset < sources.length; offset += 6) {
      const batch = sources.slice(offset, offset + 6);
      const responses = await Promise.allSettled(batch.map(listShops));
      responses.forEach((response, index) => {
        if (response.status === 'rejected') {
          partial = true;
          return;
        }
        for (const shop of response.value) {
          if (!shop.id || shops.has(String(shop.id))) continue;
          shops.set(String(shop.id), { shop, category: categoryFor(shop.name || '') || batch[index].category });
        }
      });
    }
    const locations = [...shops.values()];
    for (let offset = 0; offset < locations.length; offset += 6) {
      const batch = locations.slice(offset, offset + 6);
      const results = await Promise.allSettled(batch.map(({ shop }) => api(`/voucher/list/${encodeURIComponent(shop.id)}`)));
      results.forEach((result, index) => {
        if (result.status === 'rejected') {
          partial = true;
          return;
        }
        const { shop, category } = batch[index];
        for (const ticket of result.value || []) {
          const event = eventFromTicket(shop, ticket, category);
          if (event) availableEvents.set(event.id, event);
        }
      });
    }
    for (const [id, event] of events) {
      if (!event.sample) events.delete(id);
    }
    for (const [id, event] of availableEvents) events.set(id, event);
    state.liveStatus = partial ? 'partial' : 'ready';
  } catch {
    state.liveStatus = 'error';
  }
  renderCatalog();
}

function renderCategories() {
  get('categories').innerHTML = categories.map(category => `
    <button class="category ${category.id}" type="button" data-action="category" data-id="${category.id}" aria-pressed="${state.category === category.id}">
      <span class="category-icon">${icon(category.icon)}</span>
      <span>${category.name}</span>
      ${icon('diagonal')}
    </button>`).join('');
}

function cover(event, className = '') {
  const src = event.sample ? `./assets/${event.category}.webp` : event.image;
  const img = src ? `<img src="${escape(src)}" alt="" ${className ? '' : 'loading="lazy"'}>` : '';
  return `<div class="cover ${event.category} ${className}">${img}</div>`;
}

function card(event) {
  const status = event.sample ? '示例' : availability(event.ticket);
  const badge = status || '可抢购';
  const meta = [event.date, event.city, event.venue].filter(Boolean).map(escape).join(' · ');
  return `
    <article class="card">
      <button class="card-button" type="button" data-action="detail" data-id="${escape(event.id)}" aria-label="查看${escape(event.title)}">
        <div class="card-visual">
          ${cover(event)}
          <span class="card-category">${categoryName(event.category)}</span>
          <span class="card-status ${status ? '' : 'real'}">${badge}</span>
        </div>
        <div class="card-copy">
          <h3>${escape(event.title)}</h3>
          <p>${icon(event.date ? 'calendar' : 'pin')}<span>${meta}</span></p>
          <div class="card-bottom">
            <span class="price">${priceText(event.price)}${event.prices?.length > 1 ? '<small> 起</small>' : ''}</span>
            <span class="card-arrow">${icon('diagonal')}</span>
          </div>
        </div>
      </button>
    </article>`;
}

function renderCatalog() {
  const query = state.query.toLowerCase();
  const featured = [...events.values()].filter(event => {
    if (state.city !== '全国' && event.city !== state.city) return false;
    if (state.category && event.category !== state.category) return false;
    if (state.liveOnly && (event.sample || availability(event.ticket))) return false;
    return !query || [event.title, event.venue, event.city, categoryName(event.category)]
      .some(value => value?.toLowerCase().includes(query));
  });
  featured.sort((a, b) => {
    if (state.sort === 'price-asc') return a.price - b.price;
    if (state.sort === 'price-desc') return b.price - a.price;
    return Number(!!a.sample) - Number(!!b.sample);
  });
  get('catalog-title').textContent = state.query ? '搜索结果' : state.category ? categoryName(state.category) : '热门场次';
  const filtered = state.query || state.category || state.city !== '全国' || state.liveOnly;
  get('catalog-caption').textContent = filtered ?
    `${state.city !== '全国' ? `${state.city} · ` : ''}${state.query ? `“${state.query}” · ` : ''}共 ${featured.length} 个场次` :
    '发现近期演出、电影和展览';
  get('current-city').textContent = state.city;
  get('live-toggle').setAttribute('aria-pressed', String(state.liveOnly));
  get('account-label').textContent = state.account ? '账户' : '登录';
  get('cards').innerHTML = featured.map(card).join('');
  const pending = state.liveOnly && state.liveStatus === 'loading';
  const failed = state.liveOnly && ['error', 'partial'].includes(state.liveStatus);
  let status = '';
  if (pending) status = '<p class="catalog-message">正在查询可购场次…</p>';
  else if (failed) {
    const message = state.liveStatus === 'error' ? '暂时无法连接票务服务。' : '部分场次暂时无法加载。';
    status = `<div class="catalog-message">${message}<button class="text-button" data-action="retry" type="button">重新加载</button></div>`;
  }
  else if (!featured.length) {
    status = `<div class="catalog-message">${state.liveOnly ? '当前没有符合条件的可购场次。' : '没有找到符合条件的场次。'}
      <button class="text-button" data-action="browse" type="button">查看全部票务</button></div>`;
  }
  get('catalog-status').innerHTML = status;
}

function openDialog(content, kind = '') {
  dialog.dataset.kind = kind;
  dialogBody.innerHTML = content;
  if (!dialog.open) dialog.showModal();
  dialog.scrollTop = 0;
}

function heading(kicker, title) {
  return `<div class="dialog-kicker">${kicker}</div><h2 id="dialog-title">${title}</h2>`;
}

function showCities() {
  openDialog(`${heading('按城市浏览', '选择城市')}
    <div class="city-grid">${cities.map(city => `<button class="choice" type="button" data-action="city" data-id="${city}"
      aria-pressed="${state.city === city}">${city}</button>`).join('')}</div>`);
}

function showDetail(event, note = '') {
  const unavailable = event.sample ? '示例场次，暂不售票' : availability(event.ticket);
  const description = [event.description, event.ticket?.rules].filter(Boolean).map(escape).join('\n');
  const deadline = event.ticket?.endTime ? String(event.ticket.endTime).replace('T', ' ').slice(0, 16) : '';
  const start = event.ticket?.beginTime ? String(event.ticket.beginTime).replace('T', ' ').slice(0, 16) : '';
  state.draft = event.id;
  openDialog(`${cover(event, 'detail-cover')}
    <div class="detail-body">
      ${heading(`${categoryName(event.category)}${event.sample ? ' · 示例场次' : ''}`, escape(event.title))}
      <div class="detail-facts">
        ${event.date ? `<p>${icon('calendar')}${escape(event.date)}</p>` : ''}
        <p>${icon('pin')}${[event.city, event.venue, event.address].filter(Boolean).map(escape).join(' · ')}</p>
        ${start && deadline ? `<p>${icon('calendar')}售票时间 ${escape(start)} 至 ${escape(deadline)}</p>` : ''}
      </div>
      ${description ? `<p class="detail-description">${description}</p>` : ''}
      <h3>票档${event.sample ? '预览' : ''}</h3>
      <div class="price-list">${(event.prices || [event.price]).map(amount => `<span class="choice">${priceText(amount)}</span>`).join('')}</div>
      <p class="form-note" id="detail-note" role="status">${escape(note)}</p>
      <div class="detail-buy">
        <span>${event.sample ? '示例价格' : '每人限购一张'}<strong class="price">${priceText(event.price)}${event.sample && event.prices.length > 1 ? '<small> 起</small>' : ''}</strong></span>
        <button class="button primary" type="button" data-id="${escape(event.id)}" data-action="buy" ${unavailable ? 'disabled' : ''}>${unavailable || '立即抢票'}</button>
      </div>
    </div>`, 'detail');
}

async function verifyAccount() {
  if (!state.token) return null;
  try {
    const account = await api('/user/me', { auth: true });
    if (!account?.id) throw new Error('无法读取账户。');
    state.account = account;
    return account;
  } catch (error) {
    if (error.status === 401) signOut();
    throw error;
  }
}

function signOut() {
  state.token = '';
  state.account = null;
  try {
    sessionStorage.removeItem('token');
  } catch {
    // 浏览器禁用存储时，当前页面仍可退出。
  }
  renderCatalog();
}

function loginForm(continuation = '', error = '') {
  openDialog(`${heading('票来账户', '手机号登录')}
    <form id="login-form" data-next="${continuation}">
      <label for="phone">手机号</label>
      <input id="phone" type="tel" inputmode="numeric" name="phone" autocomplete="tel-national" placeholder="请输入 11 位手机号" required pattern="1[3-9][0-9]{9}" maxlength="11">
      <label for="code">验证码</label>
      <div class="code-row">
        <input id="code" name="code" inputmode="numeric" autocomplete="one-time-code" placeholder="请输入 6 位验证码" required pattern="[0-9]{6}" maxlength="6">
        <button class="choice" type="button" data-action="code" id="send-code">获取验证码</button>
      </div>
      <p id="login-note" class="form-note" role="status">${escape(error)}</p>
      <button class="button primary full" type="submit">登录</button>
    </form>`, 'login');
  updateCodeButton();
}

function updateCodeButton() {
  const phone = get('phone');
  const button = get('send-code');
  if (!phone || !button || button.dataset.pending) return;
  const remaining = Math.ceil(((state.codesUntil.get(phone.value.trim()) || 0) - Date.now()) / 1000);
  button.disabled = remaining > 0;
  button.textContent = remaining > 0 ? `${remaining} 秒后重试` : '获取验证码';
}

async function sendCode(button) {
  const field = get('phone');
  if (!field.reportValidity()) return;
  const phone = field.value.trim();
  const note = get('login-note');
  button.dataset.pending = 'true';
  button.disabled = true;
  note.textContent = '正在请求验证码…';
  try {
    await api(`/user/code?phone=${encodeURIComponent(phone)}`, { method: 'POST' });
    state.codesUntil.set(phone, Date.now() + 60_000);
    note.textContent = '验证码请求已受理。';
  } catch (error) {
    note.textContent = error.message;
  } finally {
    delete button.dataset.pending;
    updateCodeButton();
  }
}

async function login(form) {
  const data = Object.fromEntries(new FormData(form));
  const note = get('login-note');
  const button = form.querySelector('[type=submit]');
  note.textContent = '正在登录…';
  button.disabled = true;
  try {
    const token = await api('/user/login', { method: 'POST', data });
    if (typeof token !== 'string' || !token) throw new Error('登录服务未返回有效会话。');
    state.token = token;
    await verifyAccount();
    writeStorage(sessionStorage, 'token', state.token);
    renderCatalog();
    if (!dialog.open || !form.isConnected) return;
    if (form.dataset.next === 'buy') {
      const event = events.get(state.draft);
      if (event) showDetail(event, '登录成功，请确认后提交抢票。');
    } else if (form.dataset.next === 'orders') {
      showOrders();
    } else {
      showAccount();
    }
  } catch (error) {
    note.textContent = error.message;
  } finally {
    button.disabled = false;
  }
}

function showAccount() {
  if (!state.account) return loginForm();
  openDialog(`${heading('票来账户', escape(state.account.nickName || '已登录'))}
    <div class="dialog-actions">
      <button class="button primary" type="button" data-action="orders">我的订单</button>
      <button class="choice" type="button" data-action="logout">退出当前会话</button>
    </div>`);
}

function orderKey(userId) {
  return `ticket-orders-${userId}`;
}

function recordsFor(userId) {
  const records = readStorage(localStorage, orderKey(userId), []);
  return Array.isArray(records) ? records : [];
}

function showOrders() {
  if (!state.account) return loginForm('orders');
  const orders = recordsFor(state.account.id);
  openDialog(`${heading('购票记录', '我的订单')}
    <p class="dialog-note">显示当前浏览器提交的抢票记录。</p>
    <div class="order-list">${orders.length ? orders.map(order => `
      <article class="order"><div><h3>${escape(order.title)}</h3><p>订单号 ${escape(order.id)}</p></div><span>已受理</span></article>`).join('') :
      '<p class="empty-order">当前浏览器暂无抢票记录。</p>'}</div>`);
}

async function buy(event, button) {
  if (event.sample || availability(event.ticket) || state.buying.has(event.id)) return;
  if (!state.account) return loginForm('buy');
  const userId = state.account.id;
  const note = get('detail-note');
  state.buying.add(event.id);
  button.disabled = true;
  note.textContent = '正在核对票档…';
  try {
    const tickets = await api(`/voucher/list/${encodeURIComponent(event.shopId)}`) || [];
    const current = tickets.find(ticket => String(ticket.id) === String(event.ticket.id));
    if (!current) {
      events.delete(event.id);
      throw new Error('此票档已下架。');
    }
    const previousPrice = event.price;
    event.ticket = current;
    event.price = Number(current.payValue) / 100;
    const unavailable = availability(current);
    if (unavailable) throw new Error(unavailable);
    if (event.price !== previousPrice) {
      if (dialog.open && button.isConnected) showDetail(event, '票价已更新，请确认后重新提交。');
      return;
    }
    if (!dialog.open || !button.isConnected) return;
    note.textContent = '正在提交抢票请求…';
    const id = await api(`/voucher-order/seckill/${encodeURIComponent(current.id)}`, { method: 'POST', auth: true, order: true });
    if (!id || !/^\d+$/.test(String(id))) throw new Error('票务服务未返回有效订单号。');
    const records = recordsFor(userId).filter(order => order.id !== id);
    records.unshift({ id, title: event.title });
    const saved = writeStorage(localStorage, orderKey(userId), records);
    if (dialog.open && button.isConnected) {
      openDialog(`${heading('购票记录', '抢票请求已受理')}
        <p class="dialog-note">订单号 <strong class="order-id">${escape(id)}</strong></p>
        <p class="dialog-note">${saved ? '可在我的订单查看这条受理记录。' : '当前浏览器无法保存记录，请记下订单号。'}</p>
        <div class="dialog-actions"><button class="button primary" type="button" data-action="orders">查看我的订单</button></div>`);
    }
    event.ticket = { ...current, stock: Math.max(0, Number(current.stock) - 1) };
  } catch (error) {
    if (error.status === 401) {
      signOut();
      if (dialog.open && button.isConnected) loginForm('buy', '登录已失效，请重新登录。');
    } else {
      note.textContent = error.message;
    }
  } finally {
    state.buying.delete(event.id);
    const unavailable = events.has(event.id) ? availability(event.ticket) : '票档已下架';
    button.disabled = !!unavailable;
    button.textContent = unavailable || '立即抢票';
    renderCatalog();
  }
}

function goToCatalog() {
  get('tickets').scrollIntoView({ block: 'start' });
}

document.addEventListener('click', event => {
  const control = event.target.closest('[data-action]');
  if (!control) return;
  const { action, id } = control.dataset;
  switch (action) {
    case 'browse':
      event.preventDefault();
      Object.assign(state, { category: '', city: '全国', query: '', liveOnly: false, sort: 'recommended' });
      get('search').value = '';
      get('sort').value = state.sort;
      renderCategories();
      renderCatalog();
      goToCatalog();
      break;
    case 'category':
      state.category = state.category === id ? '' : id;
      renderCategories();
      renderCatalog();
      get('categories').querySelector(`[data-id="${id}"]`).focus({ preventScroll: true });
      goToCatalog();
      break;
    case 'live':
      state.liveOnly = !state.liveOnly;
      if (state.liveOnly && ['idle', 'error', 'partial'].includes(state.liveStatus)) void loadLive();
      else renderCatalog();
      break;
    case 'retry': void loadLive(); break;
    case 'cities': showCities(); break;
    case 'city':
      state.city = id;
      renderCatalog();
      dialog.close();
      goToCatalog();
      break;
    case 'detail':
      if (events.has(id)) showDetail(events.get(id));
      break;
    case 'account': showAccount(); break;
    case 'orders': showOrders(); break;
    case 'logout':
      signOut();
      dialog.close();
      break;
    case 'code': void sendCode(control); break;
    case 'buy':
      if (events.has(id)) void buy(events.get(id), control);
      break;
    case 'close': dialog.close(); break;
  }
});

document.addEventListener('submit', event => {
  if (event.target.id === 'search-form') {
    event.preventDefault();
    state.query = get('search').value.trim();
    state.category = '';
    renderCategories();
    renderCatalog();
    goToCatalog();
  } else if (event.target.id === 'login-form') {
    event.preventDefault();
    void login(event.target);
  }
});

get('search').addEventListener('input', event => {
  if (event.target.value || !state.query) return;
  state.query = '';
  renderCatalog();
});

get('sort').addEventListener('change', event => {
  state.sort = event.target.value;
  renderCatalog();
});

dialog.addEventListener('input', event => {
  if (event.target.id === 'phone') updateCodeButton();
});

dialog.addEventListener('click', event => {
  if (event.target === dialog) dialog.close();
});

document.addEventListener('error', event => {
  if (event.target.matches?.('.cover img')) event.target.hidden = true;
}, true);

setInterval(updateCodeButton, 1000);
renderCategories();
renderCatalog();
void loadLive();
if (state.token) verifyAccount().then(renderCatalog).catch(() => {});
