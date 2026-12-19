import { Chart, Legend, Tooltip } from 'chart.js';

Chart.register(Legend, Tooltip);

Chart.defaults.color = '#687785';
Chart.defaults.font.family = 'Inter, ui-sans-serif, system-ui, -apple-system, sans-serif';
Chart.defaults.font.size = 11;
Chart.defaults.borderColor = '#e9edf0';
Chart.defaults.plugins.legend.labels.boxWidth = 10;
Chart.defaults.plugins.legend.labels.boxHeight = 10;
Chart.defaults.plugins.legend.labels.padding = 18;
Chart.defaults.plugins.tooltip.backgroundColor = '#25313d';
Chart.defaults.plugins.tooltip.padding = 12;
Chart.defaults.plugins.tooltip.cornerRadius = 8;
