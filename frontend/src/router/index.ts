import { createRouter, createWebHistory } from 'vue-router'
import OverviewView from '../views/OverviewView.vue'
import TransactionsView from '../views/TransactionsView.vue'
import HeatmapView from '../views/HeatmapView.vue'
import TrendsView from '../views/TrendsView.vue'
import UploadView from '../views/UploadView.vue'
import MerchantRulesView from '../views/MerchantRulesView.vue'
import DepositsView from '../views/DepositsView.vue'
import AccountsView from '../views/AccountsView.vue'

export default createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/overview' },
    { path: '/overview', component: OverviewView },
    { path: '/transactions', component: TransactionsView },
    { path: '/heatmap', component: HeatmapView },
    { path: '/trends', component: TrendsView },
    { path: '/deposits', component: DepositsView },
    { path: '/accounts', component: AccountsView },
    { path: '/merchants', component: MerchantRulesView },
    { path: '/upload', component: UploadView },
    // страницы v1, которых больше нет
    { path: '/:pathMatch(.*)*', redirect: '/overview' }
  ]
})
