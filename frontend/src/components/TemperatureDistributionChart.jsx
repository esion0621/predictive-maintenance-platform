import React, { useEffect, useRef } from 'react'
import * as echarts from 'echarts'
import './TemperatureDistributionChart.css'

/**
 * 设备实时温度分布：按设备展示后端返回的当前温度（真实数据，不是趋势）。
 * 只统计在线设备；没有在线设备时显示"暂无数据"。
 */
const TemperatureDistributionChart = ({ devicesLatest }) => {
  const chartRef = useRef(null)
  const chartInstanceRef = useRef(null)

  useEffect(() => {
    if (!chartRef.current) return
    const chart = echarts.init(chartRef.current)
    chartInstanceRef.current = chart

    chart.setOption({
      backgroundColor: 'transparent',
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'shadow' },
        backgroundColor: 'rgba(10,14,39,0.95)',
        borderColor: 'rgba(0,212,255,0.3)',
        textStyle: { color: '#ccd6f6' },
        formatter: params => {
          const p = params[0]
          return `${p.name}<br/>温度: <b style="color:${p.color}">${p.value[1]} °C</b>`
        }
      },
      grid: { left: '3%', right: '3%', bottom: '8%', top: '8%', containLabel: true },
      xAxis: {
        type: 'category',
        name: '设备',
        data: [],
        axisLabel: { color: '#5a6380', interval: 9, rotate: 45, fontSize: 10 }
      },
      yAxis: {
        type: 'value',
        name: '温度 °C',
        nameTextStyle: { color: '#8892b0' },
        axisLabel: { color: '#5a6380' },
        splitLine: { lineStyle: { color: 'rgba(26,37,85,0.3)' } }
      },
      visualMap: {
        show: false,
        dimension: 1,
        min: 20,
        max: 150,
        inRange: { color: ['#00e5a0', '#ff6b35', '#ff2d55'] }
      },
      series: [{
        type: 'bar',
        data: [],
        barCategoryGap: '20%'
      }]
    })

    const handleResize = () => chart.resize()
    window.addEventListener('resize', handleResize)
    return () => {
      window.removeEventListener('resize', handleResize)
      chart.dispose()
    }
  }, [])

  useEffect(() => {
    const chart = chartInstanceRef.current
    if (!chart) return
    const online = devicesLatest.filter(d => d.online !== false && d.temperature !== null && d.temperature !== undefined)
    const sorted = [...online].sort((a, b) => (a.deviceId || '').localeCompare(b.deviceId || ''))
    chart.setOption({
      xAxis: { data: sorted.map(d => d.deviceId || '') },
      series: [{ data: sorted.map(d => [d.deviceId, d.temperature]) }]
    })
  }, [devicesLatest])

  const hasOnlineDevice = devicesLatest.some(d => d.online !== false && d.temperature != null)

  return (
    <div className="temp-dist-wrapper">
      <div ref={chartRef} className="temp-dist-chart" style={{ display: hasOnlineDevice ? 'block' : 'none' }} />
      {!hasOnlineDevice && <div className="temp-dist-empty">暂无数据（没有在线设备）</div>}
    </div>
  )
}

export default TemperatureDistributionChart
