export const categories = [
  { id: 'concert', name: '演唱会', icon: 'headphones', keywords: ['演唱会', '音乐会', '巡演'], venues: ['音乐厅', '体育馆', '奥体中心'] },
  { id: 'comedy', name: '脱口秀', icon: 'microphone', keywords: ['脱口秀', '单口喜剧', '即兴喜剧', '喜剧专场'], venues: ['喜剧'] },
  { id: 'theater', name: '话剧歌剧', icon: 'theater', keywords: ['话剧', '歌剧', '音乐剧', '舞台剧', '芭蕾', '舞蹈剧'], venues: ['剧院', '剧场'] },
  { id: 'film', name: '电影', icon: 'film', keywords: ['电影', '影展', '观影'], venues: ['影院', '影城'] },
  { id: 'exhibit', name: '展览', icon: 'picture', keywords: ['展览', '艺术展', '摄影展'], venues: ['美术馆', '博物馆'] },
  { id: 'festival', name: '音乐节', icon: 'music', keywords: ['音乐节', '音乐嘉年华'] },
];

export const cities = ['全国', '杭州', '上海', '北京', '广州', '深圳', '成都', '南京', '苏州', '武汉', '重庆', '西安'];

export function categoryFor(text) {
  return [...categories].reverse().find(category => category.keywords.some(keyword => text.includes(keyword)))
    || categories.find(category => category.venues?.some(venue => text.includes(venue)));
}

export function cityFor(shop) {
  const parts = [shop.address, shop.area, shop.name].filter(Boolean);
  return cities.slice(1).find(city => parts.some(part => part.includes(city))) || '';
}

const examples = [
  ['neon', 'concert', '霓虹回声巡演 · 杭州站', '杭州', '杭州奥体中心体育馆', '12.19 周六 19:30', [380, 580, 880], '合成器、吉他和一整晚的蓝色灯光。霓虹回声乐队带来两小时的现场演出。'],
  ['laugh', 'comedy', '今晚有点好笑 · 脱口秀专场', '上海', '上海喜剧剧场', '12.12 周六 20:00', [99, 159], '四位演员轮番登台，把生活里说不出口的小事讲成段子。'],
  ['letter', 'theater', '第十二封信 · 原创音乐剧', '北京', '北京保利剧院', '12.18–12.20', [180, 280, 480], '十二封迟到的信件串起两座城市的故事。原创配乐与现场乐队共同完成这场演出。'],
  ['tide', 'film', '潮汐来信 · 冬日特别放映', '杭州', '杭州艺术影院', '12.13 周日 14:30', [45, 65], '一封在退潮时被发现的信，让两位陌生人重新回到他们离开的海边小镇。'],
  ['light', 'exhibit', '光落下的地方 · 城市摄影展', '上海', '上海西岸艺术中心', '12.10–01.10', [68, 98], '从日出到夜幕，三组摄影作品记录城市的光线和街道。'],
  ['wave', 'festival', '冬日声浪音乐节', '成都', '成都露天音乐公园', '12.26 周六 14:00', [268, 428], '从午后到夜晚，独立摇滚、民谣与电子音乐在户外舞台接连上演。'],
];

export const sampleEvents = examples.map(([id, category, title, city, venue, date, prices, description]) => ({
  id, category, title, city, venue, date, prices, description, sample: true, price: prices[0],
}));
