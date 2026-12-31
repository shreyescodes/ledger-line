import {
  Bar,
  BarChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';

export default function ConsumerChart({
  data,
}: {
  data: { name: string; lag: number }[];
}) {
  return (
    <div className="chart" aria-hidden="true">
      <ResponsiveContainer
        width="100%"
        height="100%"
        initialDimension={{ width: 640, height: 220 }}
      >
        <BarChart data={data}>
          <XAxis dataKey="name" tick={{ fill: '#53675f' }} />
          <YAxis allowDecimals={false} />
          <Tooltip />
          <Bar dataKey="lag" fill="#147963" radius={[4, 4, 0, 0]} />
        </BarChart>
      </ResponsiveContainer>
    </div>
  );
}
